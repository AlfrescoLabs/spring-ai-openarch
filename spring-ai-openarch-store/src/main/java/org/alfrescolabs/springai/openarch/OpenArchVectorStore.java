/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.alfrescolabs.springai.openarch;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import org.springframework.ai.document.Document;
import org.springframework.ai.document.DocumentMetadata;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.vectorstore.AbstractVectorStoreBuilder;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionConverter;
import org.springframework.ai.vectorstore.observation.AbstractObservationVectorStore;
import org.springframework.ai.vectorstore.observation.VectorStoreObservationContext;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.Assert;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriUtils;

/**
 * Spring AI {@link org.springframework.ai.vectorstore.VectorStore} backed by Hyland OpenArch.
 *
 * <h2>Storage model</h2>
 * <p>Each Spring AI {@link Document} becomes one {@code SysFile} document under
 * {@code basePath}, named after the document id:</p>
 * <ul>
 * <li>{@code cin_id} holds the Spring AI document id.</li>
 * <li>{@code cin_sourceId} holds {@code spring-ai:<collection>}, which scopes every query to
 * this store.</li>
 * <li>{@code cin_ingestProperties} holds the metadata map. Filter expressions run against
 * it.</li>
 * </ul>
 * <p>The vector and the text go into a {@code SysEmbeddings} child named
 * {@code _e_<embeddingType>}. Its content is a one-row Parquet file, uploaded first through
 * {@code /api/upload}. Hyland OpenArch indexes that row and serves it from
 * {@code POST /api/query/embeddings}.</p>
 *
 * <h2>Hybrid search</h2>
 * <p>With {@code hybridSearch(true)}, each search also sends the query text as keywords
 * ({@code chunkFTS}). The engine runs the vector search and a keyword match on the passage text
 * in one call and fuses the two ranked lists with Reciprocal Rank Fusion. The result is a union:
 * a passage found by meaning alone still comes back.</p>
 *
 * <h2>Scores</h2>
 * <p>The document score is the cosine similarity between the query vector and the passage
 * vector, computed by the store from the vector that comes with each hit. It means the same with
 * and without hybrid search, so one {@code similarityThreshold} fits both. The {@code distance}
 * metadata is {@code 1 - score}. The results keep the engine order, and the engine score (an RRF
 * value in hybrid mode) is in the {@value #ENGINE_SCORE_METADATA_KEY} metadata.</p>
 *
 * <h2>Connection</h2>
 * <p>The {@link RestClient} must carry the engine base URL, the credentials and the
 * {@code HXCS-REPOSITORY} header. See {@link #restClient(String, String, String, String)}.</p>
 *
 * <h2>Readers</h2>
 * <p>A document can name who may read it, in the metadata key {@value #READERS_METADATA_KEY}: a list
 * of user and group names that Hyland OpenArch knows, or one string with names separated by
 * commas. {@code add} writes them into the ACL of the stored document as {@code Read} grants and
 * does not store the key as metadata. The engine then returns the document only to those readers,
 * to the users that the {@code basePath} folder grants, and to administrators. With
 * {@code readersOnly(true)}, the document does not inherit the folder grants: only its readers,
 * the store account and administrators can read it.</p>
 * <p>Writing an ACL needs the {@code ManageSecurity} permission, which {@code Everything}
 * includes. Give the store account {@code Everything} on {@code basePath}.</p>
 *
 * <h2>End users</h2>
 * <p>A search runs as the store account, unless an end user is bound with
 * {@link OpenArchIdentity#callAs(OpenArchUser, Supplier)} or supplied by
 * {@code userSource}. Then the engine call uses that user's credentials, and Hyland OpenArch
 * returns only what the user may read. With {@code requireUser(true)}, a search with no end user
 * fails instead of running as the store account. Writes always run as the store account, unless
 * they run inside {@code callAs}.</p>
 *
 * <h2>Consistency</h2>
 * <p>The Hyland OpenArch query index is eventually consistent. With
 * {@code waitForIndexing(true)} (the default), each write waits for the index before it
 * returns, so a search right after {@code add} sees the new documents.</p>
 */
public class OpenArchVectorStore extends AbstractObservationVectorStore implements InitializingBean {

	public static final String PROVIDER = "hyland_openarch";

	public static final String DEFAULT_BASE_PATH = "/spring-ai";

	public static final String DEFAULT_COLLECTION = "default";

	public static final String DEFAULT_EMBEDDING_TYPE = "spring-ai";

	/**
	 * Vector length of the Hyland OpenArch embeddings index. The index accepts only this length,
	 * so shorter vectors are padded with zeros. Zero padding keeps cosine, dot product and
	 * Euclidean results unchanged.
	 */
	public static final int DEFAULT_INDEX_DIMENSIONS = 1024;

	/** Metadata key with the user and group names that may read a document. */
	public static final String READERS_METADATA_KEY = "openarch_readers";

	/** Metadata key with the score of the engine: {@code 1 / (1 + d2)}, or an RRF value in hybrid mode. */
	public static final String ENGINE_SCORE_METADATA_KEY = "openarch_score";

	/** The Hyland OpenArch principal that every user has. */
	public static final String EVERYONE = "__Everyone__";

	static final String SOURCE_PREFIX = "spring-ai:";

	private static final String MIXIN_CIN_REMOTE = "CinRemote";

	private static final String MIXIN_HAS_EMBEDDINGS = "SysHasEmbeddings";

	private static final int PAGE_SIZE = 100;

	private static final int INDEX_WAIT_SECONDS = 30;

	private static final ParameterizedTypeReference<Map<String, Object>> JSON_MAP = new ParameterizedTypeReference<>() {
	};

	private final RestClient restClient;

	private final String basePath;

	private final String collection;

	private final String embeddingType;

	private final boolean initializeSchema;

	private final boolean waitForIndexing;

	private final int indexDimensions;

	private final boolean readersOnly;

	private final boolean hybridSearch;

	private final boolean requireUser;

	private final Supplier<OpenArchUser> userSource;

	private final ObservationRegistry observationRegistry;

	private final String accountName;

	private final FilterExpressionConverter filterConverter = new OpenArchFilterExpressionConverter();

	/** ACL principal of each user or group name. The engine reads its users only at startup. */
	private final Map<String, Map<String, Object>> principals = new ConcurrentHashMap<>();

	protected OpenArchVectorStore(Builder builder) {
		super(builder);
		// The interceptor sends the credentials of a bound end user instead of the store account.
		this.restClient = builder.restClient.mutate().requestInterceptor(OpenArchIdentity.INTERCEPTOR).build();
		this.basePath = normalizePath(builder.basePath);
		this.collection = builder.collection;
		this.embeddingType = builder.embeddingType;
		this.initializeSchema = builder.initializeSchema;
		this.waitForIndexing = builder.waitForIndexing;
		this.indexDimensions = builder.indexDimensions;
		this.readersOnly = builder.readersOnly;
		this.hybridSearch = builder.hybridSearch;
		this.requireUser = builder.requireUser;
		this.userSource = builder.userSource;
		this.observationRegistry = builder.getObservationRegistry();
		this.accountName = builder.accountName;
	}

	public static Builder builder(RestClient restClient, EmbeddingModel embeddingModel) {
		return new Builder(restClient, embeddingModel);
	}

	/**
	 * Builds a {@link RestClient} for a Hyland OpenArch engine with HTTP Basic credentials.
	 * @param baseUrl engine URL, for example {@code http://localhost:8080}
	 * @param username engine user
	 * @param password engine password
	 * @param repositoryId repository, usually {@code default}
	 * @return a configured client
	 */
	public static RestClient restClient(String baseUrl, String username, String password, String repositoryId) {
		return RestClient.builder()
			.baseUrl(baseUrl)
			.defaultHeaders(headers -> {
				headers.setBasicAuth(username, password);
				headers.set("HXCS-REPOSITORY", repositoryId);
			})
			.build();
	}

	/**
	 * Creates the missing folders of {@code basePath} when {@code initializeSchema} is set.
	 * Existing folders are only read, so a non-admin user works when an admin has created the
	 * base path and given that user access to it.
	 */
	@Override
	public void afterPropertiesSet() {
		if (!this.initializeSchema) {
			return;
		}
		String parent = "";
		for (String segment : this.basePath.substring(1).split("/")) {
			String path = parent + "/" + segment;
			if (!folderExists(path)) {
				try {
					this.restClient.post()
						.uri(pathUri(parent, "enforceSysName=true"))
						.contentType(MediaType.APPLICATION_JSON)
						.body(Map.of("sys_primaryType", "SysFolder", "sys_name", segment))
						.retrieve()
						.toBodilessEntity();
				}
				catch (HttpClientErrorException.Conflict ex) {
					// Created in the meantime.
				}
			}
			parent = path;
		}
	}

	private boolean folderExists(String path) {
		try {
			this.restClient.get().uri(pathUri(path, null)).retrieve().toBodilessEntity();
			return true;
		}
		catch (HttpClientErrorException.NotFound ex) {
			return false;
		}
	}

	@Override
	public void doAdd(List<Document> documents) {
		// Resolve every reader first, so an unknown name fails before the embedding calls.
		documents.forEach(this::acl);
		List<float[]> vectors = this.embeddingModel.embed(documents, EmbeddingOptions.builder().build(),
				this.batchingStrategy);
		List<EmbeddedDocument> embedded = new ArrayList<>(documents.size());
		for (int i = 0; i < documents.size(); i++) {
			embedded.add(new EmbeddedDocument(documents.get(i), vectors.get(i)));
		}
		writeEmbedded(embedded);
	}

	@Override
	protected boolean supportsUpsert() {
		return true;
	}

	@Override
	protected void doUpsert(List<EmbeddedDocument> documents) {
		writeEmbedded(documents);
	}

	/**
	 * Writes documents with their vectors. Same id means replace, as in the other Spring AI
	 * stores: an existing document is updated in place (metadata, readers, then a new vector
	 * file), so it is never missing during the replace.
	 */
	private void writeEmbedded(List<EmbeddedDocument> documents) {
		// Resolve every reader first, so an unknown name fails before anything is written.
		List<List<Map<String, Object>>> acls = documents.stream().map(d -> acl(d.document())).toList();
		List<float[]> vectors = documents.stream().map(d -> pad(d.embedding())).toList();
		for (int i = 0; i < documents.size(); i++) {
			Document document = documents.get(i).document();
			Map<String, Object> existing = find(this.basePath + "/" + document.getId());
			if (existing == null) {
				String sysId = createParent(document, acls.get(i));
				createEmbeddingsChild(sysId, document, vectors.get(i));
			}
			else {
				String sysId = (String) existing.get("sys_id");
				updateParent(sysId, existing, document, acls.get(i));
				replaceEmbeddings(sysId, document, vectors.get(i));
			}
		}
		awaitIndex();
	}

	/**
	 * The ACL of a document from its {@value #READERS_METADATA_KEY} metadata, or {@code null}
	 * when the document names no readers and keeps the folder ACL.
	 */
	private List<Map<String, Object>> acl(Document document) {
		List<String> readers = readers(document.getMetadata().get(READERS_METADATA_KEY));
		if (readers.isEmpty()) {
			return null;
		}
		List<Map<String, Object>> acl = new ArrayList<>();
		for (String reader : readers) {
			acl.add(ace(principal(reader), "Read", true));
		}
		if (this.readersOnly) {
			// The store keeps its access, or it could not replace or delete the document later.
			acl.add(ace(principal(this.accountName), "Everything", true));
			// Blocks the folder grants. A deny entry must come after the grants.
			acl.add(ace(Map.of("user", Map.of("id", EVERYONE)), "Everything", false));
		}
		return acl;
	}

	private static List<String> readers(Object value) {
		if (value == null) {
			return List.of();
		}
		Collection<?> names;
		if (value instanceof Collection<?> collection) {
			names = collection;
		}
		else if (value instanceof String text) {
			names = Arrays.asList(text.split(","));
		}
		else {
			throw new IllegalArgumentException(READERS_METADATA_KEY
					+ " must be a list of user and group names, or one string with names separated by commas");
		}
		return names.stream().map(String::valueOf).map(String::strip).filter(name -> !name.isEmpty()).distinct()
			.toList();
	}

	private static Map<String, Object> ace(Map<String, Object> principal, String permission, boolean granted) {
		Map<String, Object> ace = new LinkedHashMap<>(principal);
		ace.put("permission", permission);
		ace.put("granted", granted);
		return ace;
	}

	/** The ACL principal of a user or group name. A user wins when a group has the same name. */
	private Map<String, Object> principal(String name) {
		if (EVERYONE.equals(name)) {
			return Map.of("user", Map.of("id", EVERYONE));
		}
		return this.principals.computeIfAbsent(name, key -> {
			Optional<String> user = findId("/api/user?name={name}", "username", key);
			if (user.isPresent()) {
				return Map.of("user", Map.of("id", user.get()));
			}
			Optional<String> group = findId("/api/group?name={name}", "name", key);
			if (group.isPresent()) {
				return Map.of("group", Map.of("id", group.get()));
			}
			throw new IllegalArgumentException("Hyland OpenArch has no user or group named '" + key + "'");
		});
	}

	/** The lookup matches parts of names, so keep only an exact match. */
	private Optional<String> findId(String uri, String field, String name) {
		List<Map<String, Object>> found = this.restClient.get()
			.uri(uri, name)
			.retrieve()
			.body(new ParameterizedTypeReference<List<Map<String, Object>>>() {
			});
		return (found == null) ? Optional.empty()
				: found.stream()
					.filter(entry -> name.equals(entry.get(field)))
					.map(entry -> (String) entry.get("id"))
					.findFirst();
	}

	@Override
	public void doDelete(List<String> idList) {
		idList.forEach(this::deleteById);
		awaitIndex();
	}

	@Override
	protected void doDelete(Filter.Expression filterExpression) {
		String hxql = scopeQuery() + " AND (" + this.filterConverter.convertExpression(filterExpression) + ")";
		List<String> sysIds = new ArrayList<>();
		int offset = 0;
		List<Map<String, Object>> page;
		do {
			page = query(hxql, PAGE_SIZE, offset);
			page.forEach(doc -> sysIds.add((String) doc.get("sys_id")));
			offset += page.size();
		}
		while (page.size() == PAGE_SIZE);
		sysIds.forEach(this::deleteBySysId);
		awaitIndex();
	}

	@Override
	public List<Document> doSimilaritySearch(SearchRequest request) {
		return searchAsUser(request, () -> this.embeddingModel.embed(request.getQuery()));
	}

	@Override
	protected boolean supportsQueryEmbeddingSearch() {
		return true;
	}

	@Override
	protected List<Document> doSimilaritySearch(float[] queryEmbedding, SearchRequest request) {
		return searchAsUser(request, () -> queryEmbedding);
	}

	private List<Document> searchAsUser(SearchRequest request, Supplier<float[]> queryEmbedding) {
		Optional<OpenArchUser> bound = OpenArchIdentity.current();
		if (bound.isPresent()) {
			return search(request, queryEmbedding);
		}
		OpenArchUser user = this.userSource.get();
		if (user != null) {
			return OpenArchIdentity.callAs(user, () -> search(request, queryEmbedding));
		}
		Assert.state(!this.requireUser, "No end user for this search, and requireUser is on: bind one with "
				+ "OpenArchIdentity.callAs or pass it in the query context under " + OpenArchIdentity.CONTEXT_KEY);
		return search(request, queryEmbedding);
	}

	private List<Document> search(SearchRequest request, Supplier<float[]> queryEmbedding) {
		String hxql = scopeQuery();
		if (request.hasFilterExpression()) {
			hxql += " AND (" + this.filterConverter.convertExpression(request.getFilterExpression()) + ")";
		}

		float[] queryVector = pad(queryEmbedding.get());
		Map<String, Object> vectorQuery = new LinkedHashMap<>();
		vectorQuery.put("vector", toDoubles(queryVector));
		vectorQuery.put("embeddingType", this.embeddingType);
		vectorQuery.put("query", hxql);
		vectorQuery.put("limit", request.getTopK());
		vectorQuery.put("offset", 0);
		boolean hybrid = this.hybridSearch && !request.getQuery().isBlank();
		if (hybrid) {
			// The engine analyzes the text (stop words, stemming) and matches any of its terms.
			vectorQuery.put("chunkFTS", request.getQuery());
		}

		Map<String, Object> result = this.restClient.post()
			.uri("/api/query/embeddings")
			.contentType(MediaType.APPLICATION_JSON)
			.body(vectorQuery)
			.retrieve()
			.body(JSON_MAP);

		List<Map<String, Object>> passages = listOf(result, "embeddings");
		List<ScoredHit> hits = new ArrayList<>();
		for (Map<String, Object> hit : passages) {
			double similarity = similarity(hit, queryVector, hybrid);
			if (similarity >= request.getSimilarityThreshold()) {
				hits.add(new ScoredHit(hit, similarity));
			}
		}
		if (hits.isEmpty()) {
			observe(hybrid, 1, passages.size(), 0);
			return List.of();
		}

		// The embeddings index returns the parent sys_id but not its metadata: read the parents in one query.
		Map<String, Map<String, Object>> parents = readParents(
				hits.stream().map(scored -> (String) scored.hit().get("sysembed_docId")).distinct().toList());

		List<Document> documents = new ArrayList<>(hits.size());
		for (ScoredHit scored : hits) {
			Map<String, Object> hit = scored.hit();
			Map<String, Object> parent = parents.get((String) hit.get("sysembed_docId"));
			if (parent == null) {
				continue;
			}
			double similarity = scored.similarity();
			Map<String, Object> metadata = new HashMap<>(mapOf(parent, "cin_ingestProperties"));
			metadata.put(DocumentMetadata.DISTANCE.value(), 1.0 - similarity);
			metadata.put(ENGINE_SCORE_METADATA_KEY, score(hit));
			documents.add(Document.builder()
				.id((String) parent.get("cin_id"))
				.text((String) hit.get("sysembed_text"))
				.metadata(metadata)
				.score(similarity)
				.build());
		}
		observe(hybrid, 2, passages.size(), documents.size());
		return documents;
	}

	/** Adds the facts of a search to the current vector store observation, if any. */
	private void observe(boolean hybrid, int engineCalls, int passages, int results) {
		Observation observation = (this.observationRegistry != null) ? this.observationRegistry.getCurrentObservation()
				: null;
		if (observation == null || !(observation.getContext() instanceof VectorStoreObservationContext)) {
			return;
		}
		observation.lowCardinalityKeyValue("openarch.search.mode", hybrid ? "hybrid" : "vector")
			.lowCardinalityKeyValue("openarch.search.identity",
					OpenArchIdentity.current().isPresent() ? "end-user" : "service")
			.highCardinalityKeyValue("openarch.engine.calls", String.valueOf(engineCalls))
			.highCardinalityKeyValue("openarch.search.hits", String.valueOf(passages))
			.highCardinalityKeyValue("openarch.search.results", String.valueOf(results));
	}

	@Override
	public VectorStoreObservationContext.Builder createObservationContextBuilder(String operationName) {
		return VectorStoreObservationContext.builder(PROVIDER, operationName)
			.collectionName(this.collection)
			.namespace(this.basePath)
			.dimensions(this.embeddingModel.dimensions());
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> Optional<T> getNativeClient() {
		return Optional.of((T) this.restClient);
	}

	private String createParent(Document document, List<Map<String, Object>> acl) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("sys_primaryType", "SysFile");
		body.put("sys_name", document.getId());
		body.put("sys_mixinTypes", List.of(MIXIN_CIN_REMOTE, MIXIN_HAS_EMBEDDINGS));
		body.put("cin_id", document.getId());
		body.put("cin_sourceId", sourceId());
		putMetadata(body, document);
		if (acl != null) {
			body.put("sys_acl", acl);
		}
		Map<String, Object> created = withAclCheck(acl != null, () -> this.restClient.post()
			.uri(pathUri(this.basePath, "enforceSysName=true"))
			.contentType(MediaType.APPLICATION_JSON)
			.body(body)
			.retrieve()
			.body(JSON_MAP));
		Assert.state(created != null && created.get("sys_id") != null, "Hyland OpenArch returned no sys_id");
		return (String) created.get("sys_id");
	}

	/** Updates the metadata and the readers of an existing document. */
	private void updateParent(String sysId, Map<String, Object> existing, Document document,
			List<Map<String, Object>> acl) {
		Map<String, Object> body = new LinkedHashMap<>();
		putMetadata(body, document);
		boolean hadAcl = existing.get("sys_acl") instanceof List<?> old && !old.isEmpty();
		if (acl != null) {
			body.put("sys_acl", acl);
		}
		else if (hadAcl) {
			// The new version names no readers: back to the folder ACL.
			body.put("sys_acl", List.of());
		}
		withAclCheck(body.containsKey("sys_acl"), () -> this.restClient.put()
			.uri("/api/documents/{id}", sysId)
			.contentType(MediaType.APPLICATION_JSON)
			.body(body)
			.retrieve()
			.toBodilessEntity());
	}

	private static void putMetadata(Map<String, Object> body, Document document) {
		Map<String, Object> metadata = new LinkedHashMap<>(document.getMetadata());
		metadata.remove(READERS_METADATA_KEY);
		body.put("cin_ingestProperties", metadata);
		body.put("cin_ingestPropertyNames", List.copyOf(metadata.keySet()));
	}

	/** Turns the engine's ManageSecurity error into a message that names the fix. */
	private <T> T withAclCheck(boolean writesAcl, Supplier<T> call) {
		try {
			return call.get();
		}
		catch (HttpClientErrorException.Forbidden ex) {
			if (writesAcl && ex.getResponseBodyAsString().contains("ManageSecurity")) {
				throw new IllegalStateException("Writing the readers of a document needs the ManageSecurity permission "
						+ "on " + this.basePath + ". Give the store account Everything on that folder.", ex);
			}
			throw ex;
		}
	}

	/** Uploads a new vector file and points the existing embeddings child at it. */
	private void replaceEmbeddings(String parentSysId, Document document, float[] vector) {
		Map<String, Object> child = find(this.basePath + "/" + document.getId() + "/_e_" + this.embeddingType);
		if (child == null) {
			createEmbeddingsChild(parentSysId, document, vector);
			return;
		}
		String uploadId = upload(EmbeddingParquet.write(
				List.of(new EmbeddingParquet.Row(document.getId(), document.getText(), vector)), this.embeddingType));
		this.restClient.put()
			.uri("/api/documents/{id}", child.get("sys_id"))
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("sysemb_embeddings", Map.of("uploadId", uploadId)))
			.retrieve()
			.toBodilessEntity();
	}

	/** The document at a path, or {@code null}. */
	private Map<String, Object> find(String absolutePath) {
		try {
			return this.restClient.get().uri(pathUri(absolutePath, null)).retrieve().body(JSON_MAP);
		}
		catch (HttpClientErrorException.NotFound ex) {
			return null;
		}
	}

	private void createEmbeddingsChild(String parentSysId, Document document, float[] vector) {
		byte[] parquet = EmbeddingParquet.write(
				List.of(new EmbeddingParquet.Row(document.getId(), document.getText(), vector)), this.embeddingType);
		String uploadId = upload(parquet);
		this.restClient.post()
			.uri("/api/documents/{id}?enforceSysName=true", parentSysId)
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("sys_primaryType", "SysEmbeddings", "sys_name", "_e_" + this.embeddingType, "sys_title",
					"Embeddings", "sysemb_embeddings", Map.of("uploadId", uploadId)))
			.retrieve()
			.toBodilessEntity();
	}

	private String upload(byte[] parquet) {
		Map<String, Object> slot = this.restClient.post().uri("/api/upload/create").retrieve().body(JSON_MAP);
		Assert.state(slot != null && slot.get("id") != null, "Hyland OpenArch returned no upload id");
		String uploadId = (String) slot.get("id");
		this.restClient.post()
			.uri("/api/upload?id={id}&fileName=embeddings.parquet&mimeType=application/x-parquet", uploadId)
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.body(parquet)
			.retrieve()
			.toBodilessEntity();
		return uploadId;
	}

	/** Deletes the document stored under the given Spring AI id, if any. Its children go with it. */
	private void deleteById(String id) {
		Map<String, Object> existing = find(this.basePath + "/" + id);
		if (existing != null && existing.get("sys_id") != null) {
			deleteBySysId((String) existing.get("sys_id"));
		}
	}

	private void deleteBySysId(String sysId) {
		this.restClient.delete()
			.uri("/api/documents/{id}", sysId)
			.retrieve()
			.onStatus(HttpStatusCode::is4xxClientError, (request, response) -> {
				if (response.getStatusCode().value() != 404) {
					throw new IllegalStateException("Delete of " + sysId + " failed: " + response.getStatusCode());
				}
			})
			.toBodilessEntity();
	}

	private Map<String, Map<String, Object>> readParents(List<String> sysIds) {
		String predicate = sysIds.stream()
			.map(sysId -> "sys_id = '" + OpenArchFilterExpressionConverter.escapeLiteral(sysId) + "'")
			.collect(Collectors.joining(" OR "));
		return query(scopeQuery() + " AND (" + predicate + ")", sysIds.size(), 0).stream()
			.collect(Collectors.toMap(doc -> (String) doc.get("sys_id"), doc -> doc, (a, b) -> a));
	}

	private List<Map<String, Object>> query(String hxql, int limit, int offset) {
		// limit must be positive: /api/query returns no rows for limit 0.
		Map<String, Object> result = this.restClient.post()
			.uri("/api/query")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("query", hxql, "limit", Math.max(limit, 1), "offset", offset))
			.retrieve()
			.body(JSON_MAP);
		return listOf(result, "documents");
	}

	private void awaitIndex() {
		if (this.waitForIndexing) {
			this.restClient.get()
				.uri("/api/query/waitForFullTextSearchIndexing?refresh=true&timeout={t}", INDEX_WAIT_SECONDS)
				.retrieve()
				.toBodilessEntity();
		}
	}

	private String scopeQuery() {
		return "SELECT * FROM SysFile WHERE cin_sourceId = '"
				+ OpenArchFilterExpressionConverter.escapeLiteral(sourceId()) + "'";
	}

	private String sourceId() {
		return SOURCE_PREFIX + this.collection;
	}

	private static URI pathUri(String absolutePath, String query) {
		String encoded = absolutePath.isEmpty() ? ""
				: java.util.Arrays.stream(absolutePath.substring(1).split("/"))
					.map(segment -> UriUtils.encodePathSegment(segment, StandardCharsets.UTF_8))
					.collect(Collectors.joining("/"));
		String uri = "/api/documents/path/" + encoded;
		return URI.create(query == null ? uri : uri + "?" + query);
	}

	private static String normalizePath(String path) {
		String trimmed = path.strip();
		if (!trimmed.startsWith("/")) {
			trimmed = "/" + trimmed;
		}
		while (trimmed.length() > 1 && trimmed.endsWith("/")) {
			trimmed = trimmed.substring(0, trimmed.length() - 1);
		}
		Assert.isTrue(trimmed.length() > 1, "basePath must not be the repository root");
		return trimmed;
	}

	private float[] pad(float[] vector) {
		Assert.isTrue(vector.length <= this.indexDimensions, () -> "The Hyland OpenArch index takes "
				+ this.indexDimensions + " dimensions, the embedding model returned " + vector.length);
		return (vector.length == this.indexDimensions) ? vector : java.util.Arrays.copyOf(vector, this.indexDimensions);
	}

	/** A hit of the embeddings query with its cosine similarity to the query. */
	private record ScoredHit(Map<String, Object> hit, double similarity) {
	}

	/**
	 * Cosine similarity of the hit to the query, from the vector that comes with the hit. Without
	 * that vector, a vector-only score converts back for unit vectors ({@code d2 = 2 - 2 cos}); a
	 * hybrid score cannot, because an RRF value depends on ranks only.
	 */
	private static double similarity(Map<String, Object> hit, float[] query, boolean hybrid) {
		if (hit.get("sysembed_vector") instanceof List<?> vector && !vector.isEmpty()) {
			double dot = 0;
			double hitNorm = 0;
			double queryNorm = 0;
			for (int i = 0; i < Math.max(vector.size(), query.length); i++) {
				double h = (i < vector.size() && vector.get(i) instanceof Number n) ? n.doubleValue() : 0.0;
				double q = (i < query.length) ? query[i] : 0.0;
				dot += h * q;
				hitNorm += h * h;
				queryNorm += q * q;
			}
			return (hitNorm == 0 || queryNorm == 0) ? 0.0 : dot / Math.sqrt(hitNorm * queryNorm);
		}
		Assert.state(!hybrid, "Hyland OpenArch returned no passage vector, which hybrid search needs for its scores");
		double score = score(hit);
		return (score > 0) ? (3.0 - 1.0 / score) / 2.0 : -1.0;
	}

	private static double score(Map<String, Object> hit) {
		Object value = hit.get("sysembed_score");
		return (value instanceof Number number) ? number.doubleValue() : 0.0;
	}

	private static List<Double> toDoubles(float[] vector) {
		List<Double> values = new ArrayList<>(vector.length);
		for (float value : vector) {
			values.add((double) value);
		}
		return values;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> listOf(Map<String, Object> source, String key) {
		Object value = (source == null) ? null : source.get(key);
		return (value instanceof List<?> list) ? (List<Map<String, Object>>) list : List.of();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> mapOf(Map<String, Object> source, String key) {
		Object value = source.get(key);
		return (value instanceof Map<?, ?> map) ? (Map<String, Object>) map : Map.of();
	}

	public static final class Builder extends AbstractVectorStoreBuilder<Builder> {

		private final RestClient restClient;

		private String basePath = DEFAULT_BASE_PATH;

		private String collection = DEFAULT_COLLECTION;

		private String embeddingType = DEFAULT_EMBEDDING_TYPE;

		private boolean initializeSchema = false;

		private boolean waitForIndexing = true;

		private int indexDimensions = DEFAULT_INDEX_DIMENSIONS;

		private boolean readersOnly = false;

		private String accountName;

		private boolean hybridSearch = false;

		private boolean requireUser = false;

		private Supplier<OpenArchUser> userSource = () -> null;

		private Builder(RestClient restClient, EmbeddingModel embeddingModel) {
			super(embeddingModel);
			Assert.notNull(restClient, "restClient must not be null");
			this.restClient = restClient;
		}

		/** Repository folder that holds the documents of this store. */
		public Builder basePath(String basePath) {
			Assert.hasText(basePath, "basePath must not be empty");
			this.basePath = basePath;
			return this;
		}

		/** Logical collection; several stores can share one {@code basePath}. */
		public Builder collection(String collection) {
			Assert.hasText(collection, "collection must not be empty");
			this.collection = collection;
			return this;
		}

		/**
		 * Embedding type label. One label per embedding model: vectors of different models must
		 * not be compared.
		 */
		public Builder embeddingType(String embeddingType) {
			Assert.hasText(embeddingType, "embeddingType must not be empty");
			this.embeddingType = embeddingType;
			return this;
		}

		/** Creates the {@code basePath} folders on startup. */
		public Builder initializeSchema(boolean initializeSchema) {
			this.initializeSchema = initializeSchema;
			return this;
		}

		/** Waits for the query index after each write. */
		public Builder waitForIndexing(boolean waitForIndexing) {
			this.waitForIndexing = waitForIndexing;
			return this;
		}

		/** Vector length of the engine index. Shorter vectors are padded with zeros. */
		public Builder indexDimensions(int indexDimensions) {
			Assert.isTrue(indexDimensions > 0, "indexDimensions must be positive");
			this.indexDimensions = indexDimensions;
			return this;
		}

		/**
		 * Documents that name readers do not inherit the folder grants: only their readers, the
		 * store account and administrators can read them. Needs {@link #accountName(String)}.
		 */
		public Builder readersOnly(boolean readersOnly) {
			this.readersOnly = readersOnly;
			return this;
		}

		/**
		 * Also matches the query text as keywords on the passage text, in the same engine call.
		 * The engine fuses both rankings. Scores stay cosine similarities.
		 */
		public Builder hybridSearch(boolean hybridSearch) {
			this.hybridSearch = hybridSearch;
			return this;
		}

		/** A search with no end user fails instead of running as the store account. */
		public Builder requireUser(boolean requireUser) {
			this.requireUser = requireUser;
			return this;
		}

		/**
		 * Supplies the end user of a search when none is bound with {@code callAs}, for example
		 * the logged-in user of the current request. Returns {@code null} when there is none.
		 */
		public Builder userSource(Supplier<OpenArchUser> userSource) {
			Assert.notNull(userSource, "userSource must not be null");
			this.userSource = userSource;
			return this;
		}

		/** User name of the store account, the user of the {@link RestClient}. */
		public Builder accountName(String accountName) {
			this.accountName = accountName;
			return this;
		}

		@Override
		public OpenArchVectorStore build() {
			if (getCustomObservationConvention() == null) {
				// Keeps the questions of users out of traces by default.
				customObservationConvention(new OpenArchObservationConvention(false));
			}
			Assert.isTrue(!this.readersOnly || (this.accountName != null && !this.accountName.isBlank()),
					"readersOnly needs accountName, the user of the store account");
			return new OpenArchVectorStore(this);
		}

	}

}
