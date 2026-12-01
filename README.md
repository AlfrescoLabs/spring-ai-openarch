# Spring AI Hyland OpenArch

A [Spring AI](https://docs.spring.io/spring-ai/reference/) `VectorStore` backed by [Hyland OpenArch](https://github.com/Hyland/OpenArch).

Hyland OpenArch is an open source content repository. It stores documents with metadata and permissions, and it indexes vectors for semantic search. With this project, a Spring AI application can use it as a vector store for RAG, with the standard `VectorStore` API.

> This is an AlfrescoLabs project. It is not an official Hyland product, and Hyland does not officially support it.

**Status:** early release, 0.1.1, published to GitHub Packages. Tested with Spring AI 2.1.0, Spring Boot 4.2.0 and Hyland OpenArch 1.0.90.

## Sample

[samples/policy-assistant](samples/policy-assistant) is a Spring Boot app that answers questions about company policies. Each user gets answers only from the documents they may read. It uses hybrid search, per-user search and modular RAG with local models.

## Modules

| Module | What it contains |
| --- | --- |
| `spring-ai-openarch-store` | `OpenArchVectorStore` and the filter converter |
| `spring-ai-autoconfigure-vector-store-openarch` | Spring Boot auto-configuration |
| `spring-ai-starter-vector-store-openarch` | Starter: store plus auto-configuration |

## Requirements

- Java 17 or later.
- A running Hyland OpenArch engine. To start one for tests, see [Build](#build).
- An `EmbeddingModel`. The engine indexes vectors of 1024 dimensions. Models with fewer dimensions also work, because the store pads vectors with zeros (see [Vector size](#vector-size)).

## Spring Boot

Add the starter:

```xml
<dependency>
    <groupId>org.alfrescolabs.springai</groupId>
    <artifactId>spring-ai-starter-vector-store-openarch</artifactId>
    <version>0.1.1</version>
</dependency>
```

Releases are on GitHub Packages, not yet on Maven Central. GitHub Packages needs a login even for public packages, so add the repository to your `pom.xml`:

```xml
<repositories>
    <repository>
        <id>github-openarch</id>
        <url>https://maven.pkg.github.com/AlfrescoLabs/spring-ai-openarch</url>
    </repository>
</repositories>
```

and a GitHub token with the `read:packages` scope to `~/.m2/settings.xml`:

```xml
<servers>
    <server>
        <id>github-openarch</id>
        <username>YOUR_GITHUB_USER</username>
        <password>YOUR_TOKEN</password>
    </server>
</servers>
```

Or build from source with `mvn install` and use the version of the POM.

Configure the engine:

```yaml
spring:
  ai:
    vectorstore:
      openarch:
        url: http://localhost:8080
        username: admin
        password: password
        collection: books
        embedding-type: mxbai-embed-large
        initialize-schema: true
```

Then use the store:

```java
@Service
class Library {

    private final VectorStore vectorStore;

    Library(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    List<Document> findRecipes() {
        vectorStore.add(List.of(
                new Document("Knead the dough for ten minutes, then bake at 220 C.", Map.of("topic", "cooking")),
                new Document("The invoice is due within 30 days.", Map.of("topic", "finance"))));

        return vectorStore.similaritySearch(SearchRequest.builder()
                .query("How do I make bread at home?")
                .filterExpression("topic == 'cooking'")
                .topK(3)
                .build());
    }
}
```

### Properties

All properties start with `spring.ai.vectorstore.openarch`.

| Property | Default | Description |
| --- | --- | --- |
| `url` | `http://localhost:8080` | Engine URL |
| `username`, `password` | none | HTTP Basic credentials |
| `repository-id` | `default` | Repository, sent in the `HXCS-REPOSITORY` header |
| `base-path` | `/spring-ai` | Repository folder that holds the documents |
| `collection` | `default` | Logical collection. Several stores can share one base path. |
| `embedding-type` | `spring-ai` | Label of the embedding model. Use one label per model. |
| `index-dimensions` | `1024` | Vector size of the engine index |
| `initialize-schema` | `false` | Create the base path folders on startup |
| `wait-for-indexing` | `true` | Wait for the search index after each write |
| `hybrid-search` | `false` | Also match the query text as keywords (see [Hybrid search](#hybrid-search)) |
| `retriever.enabled` | `false` | Create an `OpenArchDocumentRetriever` bean (needs `spring-ai-rag`, see [Modular RAG](#modular-rag)) |
| `retriever.top-k` | `4` | Documents per query for the retriever |
| `retriever.similarity-threshold` | `0.0` | Minimum cosine similarity for the retriever |
| `identity` | `service` | Who searches: `service` (the store account) or `engine-login` (the logged-in end user, see [Search as the end user](#search-as-the-end-user)) |
| `observations.include-query` | `false` | Record the query text in search spans (see [Observations](#observations)) |
| `readers-only` | `false` | Documents that name readers do not inherit the grants of the base path folder (see [Readers](#readers)) |

The store is active when `spring.ai.vectorstore.type` is `openarch` or is not set.

## Modular RAG

`OpenArchDocumentRetriever` is a Spring AI `DocumentRetriever` for `RetrievalAugmentationAdvisor`. Add `spring-ai-rag`, set `spring.ai.vectorstore.openarch.retriever.enabled=true`, and use the bean:

```java
ChatClient chatClient = chatClientBuilder
        .defaultAdvisors(RetrievalAugmentationAdvisor.builder()
                .documentRetriever(openArchDocumentRetriever)
                .build())
        .build();

String answer = chatClient.prompt()
        .user("How do I make bread at home?")
        .advisors(a -> a.param(OpenArchDocumentRetriever.FILTER_EXPRESSION, "topic == 'cooking'"))
        .call()
        .content();
```

- Each question is one search of the store: one engine call for the passages, vector only or [hybrid](#hybrid-search) as the store is configured, plus one call for their metadata.
- A filter from the request (`FILTER_EXPRESSION`, as text or as a `Filter.Expression`) is combined with the filter of the retriever using AND. It can narrow the results, never widen them. In Spring AI's `VectorStoreDocumentRetriever`, the request filter replaces the configured one.
- Without Spring Boot: `OpenArchDocumentRetriever.builder(store).topK(4).similarityThreshold(0.55).filterExpression(...).build()`.

## Without Spring Boot

```java
RestClient restClient = OpenArchVectorStore.restClient("http://localhost:8080", "admin", "password", "default");

OpenArchVectorStore store = OpenArchVectorStore.builder(restClient, embeddingModel)
        .collection("books")
        .embeddingType("mxbai-embed-large")
        .initializeSchema(true)
        .build();
store.afterPropertiesSet();
```

## How documents are stored

Each Spring AI `Document` becomes one `SysFile` document under the base path, named after the document id:

- `cin_id` holds the document id.
- `cin_sourceId` holds `spring-ai:<collection>`. Every query is limited to this value.
- `cin_ingestProperties` holds the metadata.

The vector and the text go into a child document of type `SysEmbeddings`, named `_e_<embedding-type>`. Its content is a Parquet file with one row. Hyland OpenArch indexes that row for vector search.

Adding a document with an existing id replaces it in place: the store updates the metadata and the readers, then points the `SysEmbeddings` child to a new Parquet file. The document is never missing during the replace. Deleting a document also deletes its `SysEmbeddings` child.

The store supports the Spring AI 2.1 methods that take ready vectors: `upsert(List<EmbeddedDocument>)` writes documents with vectors you already have, and `similaritySearch(float[], SearchRequest)` searches with a ready query vector. Neither calls the embedding model.

## Readers

A document can name who may read it, in the metadata key `openarch_readers`: a list of user and group names that Hyland OpenArch knows, or one string with names separated by commas.

```java
vectorStore.add(List.of(new Document("Salary bands for 2027.",
        Map.of("topic", "hr", OpenArchVectorStore.READERS_METADATA_KEY, List.of("alice", "hr-team")))));
```

`add` writes these names into the access list (ACL) of the stored document, as `Read` grants. The key is not stored as metadata. Hyland OpenArch then returns the document, in every search, only to users who may read it: its readers, the users that the base path folder grants, and administrators. A change reaches the search index in about one second.

- A name is first looked up as a user, then as a group. An unknown name fails the whole `add` before anything is written.
- With `readers-only=true`, the document does not inherit the folder grants: only its readers, the store account and administrators can read it. The store always keeps `Everything` for its own account, so it can still replace and delete the document.
- Writing an ACL needs the `ManageSecurity` permission on the base path. `Everything` includes it, `ReadWrite` does not. Without it, `add` fails with a message that says so.
- Documents without readers keep the folder ACL.

By default the store searches as its configured user, so it finds every document it can read. To give each user of your application only their documents, see [Search as the end user](#search-as-the-end-user).

## Search as the end user

With `identity=engine-login`, every search runs as the logged-in user of your application, and Hyland OpenArch returns only what that user may read. Use it when your users are users of Hyland OpenArch (for example, both use the same directory). It needs Spring Security.

```properties
spring.ai.vectorstore.openarch.username=springai
spring.ai.vectorstore.openarch.password=${OPENARCH_PASSWORD}
spring.ai.vectorstore.openarch.identity=engine-login
spring.ai.vectorstore.openarch.retriever.enabled=true
```

- The starter adds an `AuthenticationProvider` that checks each login against Hyland OpenArch. Spring Security uses it for your login form or HTTP Basic login. The principal of the session is an `OpenArchUser`.
- Each search then runs with that user's credentials: `VectorStore.similaritySearch`, `QuestionAnswerAdvisor` and `OpenArchDocumentRetriever` alike.
- `RetrievalAugmentationAdvisor` runs retrieval on its own threads. Its default executor copies the security context to them (Spring's context propagation, with an accessor that Spring Security registers), so the search still runs as the logged-in user. As a safety net, the starter also adds an advisor to every `ChatClient` that puts the user into the request context, and the retriever searches as that user on any thread. This keeps working when you give the advisor your own executor without that decorator.
- A search with no logged-in user fails. It never falls back to the store account.
- Writes (`add`, `delete`) run as the store account, which needs `Everything` on the base path to write [readers](#readers).
- Administrators skip the permission filter of the engine, so an admin user finds every document.

Without Spring Boot, bind the user yourself: `OpenArchIdentity.callAs(OpenArchUser.of(name, password), () -> store.similaritySearch(request))`, or put the `OpenArchUser` in the query context under `OpenArchIdentity.CONTEXT_KEY`.

Hyland OpenArch accepts HTTP Basic only, so the application keeps the user's password in the session for the whole session. Keep sessions in memory: a session store such as Redis or JDBC would write the password out. Applications with single sign-on (OAuth2, OpenID Connect) never see the password, so they cannot use this mode until the engine accepts tokens.

## Filters

Filter expressions are translated to HXQL, the query language of Hyland OpenArch, on the metadata fields. Supported: `==`, `!=`, `<`, `<=`, `>`, `>=`, `in`, `nin`, `&&`, `||`, `NOT`, `isNull`, `isNotNull` and groups. `in` is expanded to `OR`. Null checks become `IS NULL` and `IS NOT NULL`.

Keys must be plain identifiers: letters, digits and underscores, with dots between parts. Other keys are rejected, because a key is written into the query text. String values are escaped. Numbers and booleans are written as they are, and any other value is written as an escaped string.

## Hybrid search

Vector search finds text with the same meaning, but it can miss exact terms such as product codes, names and ids. With `hybrid-search=true` (or `hybridSearch(true)` on the builder), each search also sends the query text as keywords. Hyland OpenArch then runs the vector search and a keyword match on the passage text in one call, and fuses the two ranked lists with Reciprocal Rank Fusion (RRF).

- The result is a union, not a filter: a passage found by meaning alone still comes back, and a passage with the exact term can rank first even when its meaning is far from the question.
- The engine analyzes the keywords (it drops common English words and matches word forms) and matches any of them.
- The permissions of Hyland OpenArch and the filter expression apply to both lists.
- Scores stay cosine similarities (see [Scores](#scores)), so `similarityThreshold` means the same with and without hybrid search. A high threshold can drop a passage that was found only by its keywords.

## Scores

The document score is the cosine similarity between the query vector and the passage vector. The store computes it from the vector that comes with each hit, so it costs no extra call. The `distance` metadata is `1 - score`.

The results keep the order of the engine. The engine score is in the `openarch_score` metadata: `1 / (1 + d2)` for vector search, where `d2` is the squared Euclidean distance, and an RRF value (about 0.016 to 0.033) for hybrid search.

With `ai/mxbai-embed-large`, good matches score about 0.6 to 0.65. A `similarityThreshold` near 0.55 is a good start.

## Observations

The store reports Micrometer observations like the other Spring AI vector stores (span and metric `db.vector.client.operation`, for `add`, `delete` and `query`), when the context has an `ObservationRegistry`. The retriever searches through the store, so its searches are observed too.

Each search span also has these keys:

| Key | Values |
| --- | --- |
| `openarch.search.mode` | `vector` or `hybrid` |
| `openarch.search.identity` | `service` or `end-user` (never the user name) |
| `openarch.engine.calls` | Engine calls of the search: 2, or 1 when nothing was found |
| `openarch.search.hits` | Passages that the engine returned |
| `openarch.search.results` | Documents after the threshold |

Spring AI's default convention writes the query text into each span. With per-user search, those are the questions of your users, so this store leaves the text out. Set `observations.include-query=true` to record it, or give your own `VectorStoreObservationConvention` bean.

## Vector size

The engine index takes vectors of exactly 1024 dimensions. The store pads shorter vectors with zeros. Zero padding does not change distances, so the ranking stays the same. Vectors longer than `index-dimensions` are rejected.

Do not mix embedding models in one collection: vectors from different models cannot be compared. Use a different `embedding-type` and `collection` for each model.

## Limitations

- Each new document costs five HTTP calls: a lookup for an existing id, the document, two calls to upload the Parquet file, and the child. A replace costs six: the lookup, the metadata update, a lookup of the child, the two upload calls, and the child update. Each `add` or `delete` call also waits once for the index when `wait-for-indexing` is on. Bulk loads are slow: on a laptop, 1000 documents in 10 `add` calls took about 5 minutes (about 3 documents per second), with `wait-for-indexing` on or off.
- Writes are not atomic. A replace that fails after the metadata update leaves the new metadata with the old vector, and a new document whose child fails has no vector. Write it again to repair it.
- Writing Parquet needs `hadoop-common`, which is a large dependency.
- Per-user search needs the user's engine password (HTTP Basic only). Single sign-on applications cannot use it yet.
- The examples use `admin`, the default user of the engine image. Admin users skip the permission filter of the engine. Outside tests, use a non-admin account with rights on the base path (see [Non-admin user](#non-admin-user)).

## Build

You need Java 17 or later, Maven and Docker.

```bash
# Unit tests
mvn verify

# Integration tests against a real engine
docker compose -f docker/compose.yaml up -d --wait
OPENARCH_URL=http://localhost:8080 mvn verify
docker compose -f docker/compose.yaml down
```

`docker/compose.yaml` starts Hyland OpenArch with MongoDB and OpenSearch, for tests only. Its users come from `docker/users.yml`: `admin` / `password` (administrator) and `springai` / `springai` (non-admin). Set `OPENARCH_PORT` if port 8080 is in use. The end-to-end test also needs an embedding model; see [CONTRIBUTING.md](CONTRIBUTING.md).

### Non-admin user

A non-admin user has no rights on the root folder, so an admin creates the base path and gives the user access to it. To write [readers](#readers), give `Everything` instead of `ReadWrite`. With the test stack:

```bash
curl -u admin:password -H 'HXCS-REPOSITORY: default' -H 'Content-Type: application/json' \
  -X POST http://localhost:8080/api/documents/path/ \
  -d '{"sys_primaryType":"SysFolder","sys_name":"spring-ai","sys_acl":[{"user":{"id":"315efe3b-8001-49b0-b653-6492b3bdfd13"},"permission":"ReadWrite","granted":true}]}'

OPENARCH_URL=http://localhost:8080 OPENARCH_USER=springai OPENARCH_PASSWORD=springai mvn verify
```

The id is the id of `springai` in `docker/users.yml`. That file also has two non-admin readers for the tests: `reader-a` and `reader-b` (password same as the name; `reader-b` is in the group `readers-b`). With `initialize-schema`, the store only reads folders that exist and creates the missing ones.

## License

[Apache License 2.0](LICENSE).
