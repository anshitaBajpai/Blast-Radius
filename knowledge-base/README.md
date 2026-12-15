# Knowledge base

Runbooks and past incidents that the analyzer searches.

**The incidents are invented samples.** Nobody ran these demo services in production. Each incident
describes a failure the demo code can really have, so the search has realistic material to work with.

## Adding a document

Put a Markdown file in `runbooks/` or `incidents/`, then run `curl -X POST http://localhost:8080/api/knowledge/index`.
The file name without `.md` is the document's id. Every file starts with:

```
---
title: One line that says what the problem looks like
services: [order-service, payment-service]
date: 2026-03-04     # incidents only
severity: SEV2       # incidents only
---
```

Split the text with `##` headings. Each section is searched separately, so keep one topic per section.
