# Blast Radius: Breaking-Change Detection & Incident Triage

**Find out which services a change will break before you merge it. If something still breaks in production, trace it back to the change that caused it.**

[![CI](https://github.com/anshitaBajpai/Blast-Radius/actions/workflows/ci.yml/badge.svg)](https://github.com/anshitaBajpai/Blast-Radius/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/Java-25-orange)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F)
![Neo4j](https://img.shields.io/badge/Neo4j-graph%20%2B%20search-4581C3)
![Kafka](https://img.shields.io/badge/Kafka-events-231F20)
![Claude](https://img.shields.io/badge/AI-Claude-D97757)

You rename `amount` to `total` in a Kafka event. Your code compiles and your tests pass. In production,
another team's service starts emailing customers receipts for `null`.

The compiler couldn't warn you, because the two services only meet at runtime. Blast Radius
reads the source of all your services, works out who uses what, and comments on the pull request:

> ## Service impact: HIGH risk
>
> ### Affected services
>
> | Service              | Severity | Through                 | Why                               |
> | -------------------- | -------- | ----------------------- | --------------------------------- |
> | notification-service | BREAKING | KAFKA payment.completed | reads 'amount', which was removed |
>
> <details><summary>2 contract change(s)</summary>
>
> - FIELD_REMOVED: payment-service `payment.completed` field `amount`
> - FIELD_ADDED: payment-service `payment.completed` field `total`
>
> </details>

That is real output, shortened, from making this change to the demo services in this repository.

## What it does

- **Maps dependencies from source code.** It finds REST calls and Kafka topics across services, down to the
  fields each consumer reads, and stores them as a graph. The services can share one repository or each
  have their own, and nothing has to be installed in them.
- **Reviews pull requests.** Rules catch broken contracts. Claude then reads the diff for what rules can't
  see, such as a renamed status value or an amount that is suddenly in cents.
- **Investigates incidents.** A Splunk alert becomes a root-cause note. It brings together recent commits to
  the affected service and its neighbours, matching runbooks and similar past incidents.

## Try it

You only need Docker. Run these in Git Bash, or any shell on Mac or Linux:

```bash
git clone https://github.com/anshitaBajpai/Blast-Radius.git && cd Blast-Radius
docker compose up -d --build     # the first build takes a few minutes
```

This starts the analyzer, Neo4j and Kafka. The analyzer reads the project folder directly, so your edits
are seen at once. To run the analyzer from source instead, see the [guide](docs/guide.md#run-it).

See who depends on payment-service:

```bash
curl -X POST http://localhost:8080/api/graph/scan
curl http://localhost:8080/api/graph/dependents/payment-service
```

Now break something, and ask what it affects:

```bash
sed -i.bak 's/BigDecimal amount/BigDecimal total/' \
  demo-services/payment-service/src/main/java/com/demo/payment/messaging/PaymentCompletedEvent.java
curl http://localhost:8080/api/impact        # "risk":"HIGH", and notification-service is BREAKING
```

Undo the change:

```bash
mv demo-services/payment-service/src/main/java/com/demo/payment/messaging/PaymentCompletedEvent.java{.bak,}
```

Finally, investigate a sample alert:

```bash
curl -X POST http://localhost:8080/api/knowledge/index
bash scripts/send-alert.sh
```

All of this works without an API key. Set `ANTHROPIC_API_KEY` in your shell before `docker compose up` to add
Claude's review and root-cause analysis. Stop everything with `docker compose down`.

## Design decisions

- **Claude's answers are checked against the facts.** Services, commits and sources that don't exist are removed.
  A root cause with no real evidence left drops to low confidence.
- **Only real usage counts.** Removing a field that nobody reads is low risk, so the warnings stay worth reading.
- **It still works when the AI doesn't.** Without a key or during an outage, you get the rule findings and the evidence.
- **Pull requests are compared with the point where they branched off.** Other people's newer commits are never blamed on you.
- **Search runs locally.** Keyword and vector rankings are merged, and the embedding model runs inside the app.
- **Cost is visible.** Repeated questions are answered from a cache.

## Limits

- The scanner understands Java with `RestClient`, `WebClient`, `@HttpExchange`, `KafkaTemplate` and
  `@KafkaListener`. `RestTemplate`, Feign, `.properties` files and Spring profiles are not supported yet.
- With services in separate repositories, a pull request is checked against the other services' main
  branches, so two unmerged pull requests that clash with each other are not caught.
- Only the GitHub webhook checks who is calling. Keep the other endpoints on a trusted network.
- The Claude, GitHub and Splunk connections have been tested with stand-ins, not yet with the live services.
