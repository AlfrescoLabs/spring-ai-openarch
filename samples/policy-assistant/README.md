# Policy assistant

A Spring Boot app that answers questions about company policies stored in Hyland OpenArch. Each user gets answers only from the documents they may read: the HR team sees the salary bands, the IT team sees the VPN guide, and everyone sees the company policies.

> This is an AlfrescoLabs sample. It is not an official Hyland product, and Hyland does not officially support it. All documents and users are synthetic.

## What it shows

- The starter `spring-ai-starter-vector-store-openarch` with Spring AI 2.1 and Spring Boot 4.2.
- Ingest at startup: `TikaDocumentReader` and `TokenTextSplitter` read `src/main/resources/policies/<department>/*.md`. Each chunk gets the readers of its department (`openarch_readers`), so Hyland OpenArch filters every search by them.
- Search as the end user (`identity=engine-login`): users log in with their Hyland OpenArch account over HTTP Basic. Each search runs as that user. There is no session, so the app never keeps a password between requests.
- `GET /ask` with `ChatClient`, `RetrievalAugmentationAdvisor` and `OpenArchDocumentRetriever`, with hybrid search: the question also matches exact terms, such as an error code (see [Hybrid search off and on](#hybrid-search-off-and-on)).
- An optional `department` parameter narrows the search. It can never widen what the user may read.
- Local models with Docker Model Runner. No cloud keys.

## Users

| User | Password | Groups | Reads |
| --- | --- | --- | --- |
| `ana` | `ana` | `hr`, `members` | HR and company policies |
| `ben` | `ben` | `it`, `members` | IT and company policies |
| `carla` | `carla` | `members` | Company policies |
| `policy-app` | `policy-app` | `members` | The service account of the app. It writes the documents. |

The readers of each department are set in `application.yaml` (`policy.readers`).

## Run it

You need Docker, Java 17 or later, and Docker Model Runner with these models:

```bash
docker model pull ai/mxbai-embed-large
docker model pull ai/gemma3:4B-Q4_K_M
```

The starter is on GitHub Packages, which needs a GitHub token with the `read:packages` scope in `~/.m2/settings.xml`, under the server id `github-openarch` (see the main [README](../../README.md#spring-boot)).

Then run everything and the checks:

```bash
./run.sh
```

`run.sh` starts Hyland OpenArch, creates the `/policies` folder for the service account, starts the app, and asks the same questions as each user. The last line is `ALL PASS` when every user got only the sources they may read.

To run the steps by hand:

```bash
docker compose -f docker/compose.yaml up -d --wait openarch-app
docker compose -f docker/compose.yaml run --rm policies-folder
mvn spring-boot:run
```

## Ask

```bash
curl -u ana:ana --get http://localhost:8090/ask --data-urlencode "q=What is the yearly salary for job level 1?"
curl -u ben:ben --get http://localhost:8090/ask --data-urlencode "q=What is the yearly salary for job level 1?"
curl -u ben:ben --get http://localhost:8090/ask --data-urlencode "q=What does error VPN-417 mean?"
curl -u carla:carla --get http://localhost:8090/ask --data-urlencode "q=How many days of holiday do I have?" --data-urlencode "department=company"
```

Ana gets the salary band. Ben gets no HR document, so the model says it does not know. Each answer lists its sources with their cosine scores. From a run of `run.sh`:

```
PASS ana asks about salaries: salary-bands-2026.md (0.67), parental-leave-2026.md (0.51), expenses-2026.md (0.49), holiday-calendar-2026.md (0.41)
     38,000 to 44,000 EUR
PASS ben asks about salaries: expenses-2026.md (0.49), printing-2026.md (0.45), travel-policy-2026.md (0.42), holiday-calendar-2026.md (0.41)
     I don't know.
```

## Hybrid search off and on

Three documents have code tables in the same format: the badge reader messages (company), the printing guide and the laptop setup guide (IT). Only the exact code tells them apart. `hybrid-demo.sh` starts the app twice with one document per answer (`retriever.top-k=1`), first with hybrid search off, then on, and Ben asks about a code. It needs the stack that `run.sh` leaves running.

```bash
./hybrid-demo.sh
```

From a run:

```
ben asks: What should I do about E-5521?
hybrid false source: vpn-setup-2026.md (0.53)
           answer: I don't know.
hybrid true source: badge-reader-messages-2026.md (0.53)
           answer: Renew it at reception with your ID card.
```

Vector search alone ranks the VPN guide first, because its meaning is close to a question about a code. The keyword match on `5521` lifts the badge reader table to the top.

Two limits show up with the same data:

- The wording matters. "What does error code E-2521 mean?" returns the badge reader table in both modes: the word "code" also matches that table, and the fused rank keeps it first. The small model then answers from the wrong table. Run `./hybrid-demo.sh "What does error code E-2521 mean?"` to see it.
- With the default `top-k` of 4, both modes return the same four documents here, and the default document joiner of `RetrievalAugmentationAdvisor` sorts them by score again. Hybrid search changes which documents get in, not their order in the prompt.

## Settings

- `OPENARCH_URL` (default `http://localhost:8080`), `OPENARCH_PORT` for the compose stack.
- `MODEL_RUNNER_URL` (default `http://localhost:12434/engines/v1`) and `CHAT_MODEL` (default `ai/gemma3:4B-Q4_K_M`).
- To try a local build of the starter: run `mvn install` in the repository root, then add `-Dspring-ai-openarch.version=<the version of its POM>`.

Stop the stack and delete its data:

```bash
docker compose -f docker/compose.yaml down -v
```
