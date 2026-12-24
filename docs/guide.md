# Guide

How to run and configure every part of Blast Radius. For an overview, see the [README](../README.md).

- [Run everything](#run-it)
- [Dependency graph](#dependency-graph)
- [Services in separate repositories](#services-in-separate-repositories)
- [Impact analysis and GitHub comments](#impact-analysis)
- [Knowledge base search](#knowledge-base-search)
- [Incident assistant](#incident-assistant)
- [Evals](#evals)
- [Answer cache](#answer-cache) and [monitoring](#monitoring)
- [Useful URLs](#useful-urls)

## Demo services

```
                REST: GET /api/inventory/{sku}
order-service ───────────────────────────────▶ inventory-service
  (8081)      ───────────────────────────────▶ payment-service (8082)
     │          REST: POST /api/payments/charge        │
     │                                                 │
     │ Kafka: order.created                            │ Kafka: payment.completed
     ▼                                                 ▼
inventory-service, notification-service       order-service, notification-service
                                   (notification-service runs on 8084)
```

Links are declared in different ways on purpose, so the mapper has easy and hard cases:

- **Literal:** `@KafkaListener(topics = "order.created")`
- **Constant:** `KafkaTemplate.send(PaymentEventPublisher.TOPIC, ...)`
- **Placeholder:** `@KafkaListener(topics = "${app.kafka.topics.order-created}")`
- **Config-only:** `PaymentClient` builds its URL from `payment-service.url`, so the code never names payment-service
- **Declarative client:** `InventoryClient` is a Spring `@HttpExchange` interface

## Prerequisites

- Docker Desktop (it must be running)
- Java 25 and Maven 3.9+, only to run the demo services or to build the analyzer yourself

## Run it

The analyzer alone, with Neo4j and Kafka. This is all the dependency graph, change checks and incident
notes need:

```bash
docker compose up -d --build   # rebuild after changing the analyzer code
docker compose logs -f analyzer
docker compose down            # stop; the graph and clones are kept for next time
```

The container reads this folder read-only, including `.git` and `config/application.yml`. It passes on
`ANTHROPIC_API_KEY` and the GitHub settings from your shell when they are set.

To also run the demo services and place real orders, or to run the analyzer from source:

```bash
# 1. Start Neo4j and Kafka only
docker compose up -d neo4j kafka

# 2. Build everything
mvn package

# 3. Start each app in its own terminal (Java 25)
java -jar demo-services/payment-service/target/payment-service-0.1.0-SNAPSHOT.jar
java -jar demo-services/inventory-service/target/inventory-service-0.1.0-SNAPSHOT.jar
java -jar demo-services/notification-service/target/notification-service-0.1.0-SNAPSHOT.jar
java -jar demo-services/order-service/target/order-service-0.1.0-SNAPSHOT.jar
java -jar analyzer/target/analyzer-0.1.0-SNAPSHOT.jar

# 4. Send a test order (Git Bash)
scripts/place-order.sh                 # ends PAID
scripts/place-order.sh SKU-001 20000   # declined: ends PAYMENT_FAILED
scripts/place-order.sh SKU-003         # out of stock: HTTP 409
```

## Dependency graph

Start the analyzer (in Docker, or with `java -jar` from the repo root: it scans `demo-services/`), then:

```bash
curl -X POST http://localhost:8080/api/graph/scan                      # scan the code and rebuild the graph
curl http://localhost:8080/api/graph/dependents/payment-service        # who depends on this service
```

The scan result lists anything it could not work out under `unresolved`.
Supported: `RestClient`, `WebClient`, `@HttpExchange`, `KafkaTemplate`, `@KafkaListener`.
Not yet: `RestTemplate`, Feign, `.properties` files, Spring profiles.

## Services in separate repositories

By default the analyzer scans one folder of services. If each service has its own repository, as in most
companies, list the repositories instead. The analyzer clones them into `workspace/`, keeps them on their
main branch and fetches new commits every 5 minutes.

Create `config/application.yml` in the folder you start the analyzer from (Spring Boot reads it from there):

```yaml
analyzer:
  workspace:
    repositories:
      - url: https://github.com/acme/payment-service.git
      - url: https://github.com/acme/order-service.git
      - url: https://github.com/acme/platform.git
        path: services        # where the services are inside this repository; default: the top
        branch: develop       # default: the repository's default branch
        name: platform        # default: the end of the url
```

A repository can hold one service at the top, or a folder of services. Then:

```bash
curl http://localhost:8080/api/repositories        # each repository, its commit, and any error
curl -X POST http://localhost:8080/api/graph/scan  # fetches new commits first, then scans
```

How the other features work with several repositories:

- **Impact analysis:** say which repository changed, e.g. `/api/impact?repository=payment-service&base=...&head=...`.
  That repository is compared before and after, and every other service is taken from its main branch.
  Two unmerged pull requests in different repositories that clash with each other are not caught.
- **Pull request comments:** add the webhook to every listed repository, and give the token access to all of them.
- **Incident notes:** recent commits come from every repository with a linked service, newest first, and the
  note shows which repository each one is from.

Private repositories are cloned with `ANALYZER_GITHUB_TOKEN`, which then needs **Contents: Read** as well.
The token is only sent to the listed https addresses. Other addresses, such as `git@github.com:...`, use the
login that git has saved. `ANALYZER_WORKSPACE_FOLDER` and `ANALYZER_WORKSPACE_REFRESH` (`0s` for startup and
scans only) change the folder and the timing.

## Impact analysis

Compares the services' API and event contracts at a git commit with another version, and lists the
services that the change breaks:

```bash
curl "http://localhost:8080/api/impact"                          # uncommitted changes vs HEAD
curl "http://localhost:8080/api/impact?base=main&head=my-branch" # two branches or commits
```

`risk` is `HIGH` (something breaks), `MEDIUM` (something may break, or a field's documented meaning
such as its units changed), `LOW` (contracts changed but nobody uses what changed) or `NONE`.
Consumers are only flagged for fields they actually read, so removing an unused field is `LOW`.

The rules don't detect changes inside nested types (e.g. a renamed enum value) or changes in
behavior that leave the types and docs unchanged. The AI review below covers those.

### PR comment with AI review

```bash
curl "http://localhost:8080/api/impact/comment?base=main&head=my-branch"
```

Returns the same analysis written up as a Markdown PR comment. Claude (`claude-opus-5-5`) reviews
the diff for what the rules can't see. The AI can raise the risk but never lower it, and concerns
about services that don't exist are dropped. Without credentials, the comment still has the
rule-based findings and says the AI review was skipped.

Credentials: set `ANTHROPIC_API_KEY` in your environment.
Never put the key in a project file.
To turn the AI review off, set `ANALYZER_AI_ENABLED=false`.

The unit tests use a stand-in for Claude. Two quick checks call the real API, one for reviews and one for
incidents. They cost a little and only run when asked (the larger [evals](#evals) do too):

```bash
mvn test -Dtest='*LiveTests' -Dsia.liveClaude=true
```

### Automatic comments on GitHub

With a webhook, GitHub tells the analyzer about every new or updated pull request, and the analyzer
posts the review as a comment. Each push updates that one comment. Drafts wait until they are marked as ready.

Run the analyzer from a clone of the repository whose pull requests it should review, or list the
repositories as described in [Services in separate repositories](#services-in-separate-repositories).

1. Create a [fine-grained token](https://github.com/settings/personal-access-tokens/new) for only those
   repositories, with the permission **Pull requests: Read and write**.
2. Set two environment variables in the analyzer's terminal, then start it:
   - `ANALYZER_GITHUB_TOKEN`: the token
   - `ANALYZER_GITHUB_WEBHOOK_SECRET`: a long random text that you make up, e.g. from `openssl rand -hex 32`
3. Try it on an open pull request. This needs no webhook yet, only the same two variables (Git Bash):

   ```bash
   scripts/send-pull-request.sh OWNER/REPO NUMBER
   ```

4. GitHub can't reach `localhost`, so get a forwarding address from [smee.io](https://smee.io) and run
   (needs Node.js):

   ```bash
   npx smee-client --url https://smee.io/YOUR-CHANNEL --target http://localhost:8080/api/github/webhook
   ```

5. In the repository, open **Settings > Webhooks > Add webhook**. Use the smee address as the payload URL,
   `application/json` as the content type, and the same secret. Under "Let me select individual events",
   choose only **Pull requests**.

If no comment appears, look at the webhook's **Recent Deliveries** on GitHub, the smee window and the analyzer's log.

Good to know:

- Comments come from the account that owns the token.
- Requests without a valid signature are refused. The other endpoints have no login, so only make
  `/api/github/webhook` reachable from the internet.
- In a public repository anyone can open a pull request, and each new version of one can cost a Claude call.
- The analyzer downloads the pull request with `git fetch`, using the login that git has saved. It only
  reads the code and never runs it. Your branches and files are not touched.

## Knowledge base search

Searches the runbooks and past incidents in `knowledge-base/`. The incidents are invented samples that
match failures the demo services can have.

```bash
curl -X POST http://localhost:8080/api/knowledge/index     # read the files; repeat after editing them
curl -G http://localhost:8080/api/knowledge/search --data-urlencode "q=card charged but order shows failed"
```

Optional parameters: `service=order-service`, `type=runbook` or `type=incident`, and `limit` (5 by default).
`service` also includes the services it depends on, taken from the dependency graph, because the cause of a
failure is often upstream. Run the graph scan first to use it.

The search is hybrid. Each section of each document is ranked twice, then both rankings are merged with
reciprocal rank fusion:

- **By keyword:** Neo4j full-text index. Finds exact names such as `PAYMENT_FAILED` or a topic.
- **By meaning:** embeddings. Finds the document when the question uses different words.

The embedding model (bge-small-en-v1.5) runs inside the app, so this needs no API key and sends nothing out.
Results are always the closest matches, even when nothing in the knowledge base really fits.

`KnowledgeSearchTests` scores the search on the questions in
`analyzer/src/test/resources/knowledge-questions.json`. It needs Docker and is skipped without it.

| Search | Right document first | In the top 3 |
|---|---|---|
| Keyword only | 13 of 16 | 15 of 16 |
| Meaning only | 14 of 16 | 16 of 16 |
| Hybrid | 14 of 16 | 16 of 16 |

The set is small and was written together with the documents, so treat these numbers as a regression
check and not as proof of quality on real incidents.

## Incident assistant

Turns an alert into a note with the likely cause. With the analyzer running:

```bash
curl -X POST http://localhost:8080/api/graph/scan        # once, and after code changes
curl -X POST http://localhost:8080/api/knowledge/index   # once, and after editing documents
scripts/send-alert.sh                                    # sends scripts/sample-alert.json, prints the note
```

For each alert, the analyzer:

1. finds the affected service, from the alert's `service` field or else from its text;
2. collects the commits of the last 7 days to that service and its direct neighbours, with their diffs,
   and the closest runbooks and incidents;
3. asks Claude for the likely cause, its evidence and the next steps;
4. removes any service, commit or source that Claude names but was not given. If no evidence is left,
   the confidence becomes low;
5. stores the note in Neo4j.

Without an `ANTHROPIC_API_KEY`, the note still lists the recent changes and the closest documents.

| Endpoint | What |
|---|---|
| `POST /api/incidents/splunk` | Target for a Splunk alert's webhook action. Answers at once and investigates in the background |
| `GET /api/incidents` | The 20 newest incidents |
| `GET /api/incidents/{id}/note` | The note as Markdown; HTTP 202 while it is being written |

In the Splunk search, add a `service` field so the analyzer does not have to guess. Splunk only sends the
first result row. The same alert for the same service is investigated once per 30 minutes
(`ANALYZER_INCIDENT_REPEAT_WINDOW`).

Before using this outside your own machine:

- The endpoints have no login, and each new alert costs a Claude call. Keep them on a trusted network.
- The alert's fields and log line are sent to the Claude API, so keep personal data out of the search results.

The format follows Splunk's webhook documentation. It has not been tried with a running Splunk.

## Evals

The evals measure how good the answers are, using labelled cases in `analyzer/src/test/resources/evals/`:

- `changes.json`: 21 code changes (7 contract, 6 behaviour, 8 harmless), each with the services it should affect
- `incidents.json`: 8 incidents. Six were caused by a recent commit, hidden among harmless ones; two were not

The rules-only run is part of `mvn package`. It is the baseline that the AI review has to beat:

| Kind of change | Affected services found | False alarms |
|---|---|---|
| contract | 8 of 8 | 0 |
| behaviour | 0 of 9 | 0 |
| harmless | - | 0 |

Behaviour changes score 0 because the types and docs stay the same, which the rules can't see.

The same evals with Claude cost money (29 calls). Run them from `analyzer/` with `ANTHROPIC_API_KEY` set:

```bash
mvn test -Dtest='*EvalTests' -Dsia.liveClaude=true
```

They have not been run yet, so there are no AI scores here. Each run writes a report with the details and
an estimated cost to `analyzer/target/evals/`. The cases were written for the demo services and the set is
small, so use the scores to compare versions, not to predict accuracy on other code.

## Answer cache

Asking Claude the same question again returns the saved answer, with no second call. Any change to the
diff, evidence, prompt or model counts as a new question. Failed calls are not saved.

Answers are kept in memory for 24 hours and lost on restart. Set `ANALYZER_AI_CACHE_TTL` to change that
(for example `1h`, or `0s` to turn the cache off).

## Monitoring

Metrics are at http://localhost:8080/actuator/prometheus, ready for Prometheus to collect:

| Metric | What it tells you |
|---|---|
| `analyzer_ai_request_seconds` | How long Claude calls take, and how many fail (`outcome`) |
| `analyzer_ai_tokens_total` | Tokens used, by `type`; this is what you pay for |
| `analyzer_ai_cache_total` | Questions answered from the cache (`hit`) or sent to Claude (`miss`) |
| `analyzer_github_review_seconds` | How long pull request reviews take, and how many fail (`outcome`) |
| `analyzer_incident_investigation_seconds` | How long investigations take, by final `status` |
| `analyzer_incident_repeated_total` | Repeated alerts that did not start a new investigation |

Like the other endpoints, this one has no login.

## Useful URLs

| URL | What |
|---|---|
| http://localhost:7474 | Neo4j Browser (user `neo4j`, password `localdevpassword`) |
| http://localhost:8080/actuator/health | Analyzer health, including Neo4j |
| http://localhost:8080/actuator/prometheus | Analyzer metrics |
| http://localhost:8080/api/graph/stats | Node and relationship counts in the graph |
| http://localhost:808[1-4]/actuator/health | Demo service health |
