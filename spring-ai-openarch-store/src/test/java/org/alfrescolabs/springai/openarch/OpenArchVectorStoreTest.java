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

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenArchVectorStoreTest {

	private static final String URL = "http://openarch";

	private MockRestServiceServer server;

	private OpenArchVectorStore store;

	private RestClient restClient;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder().baseUrl(URL);
		this.server = MockRestServiceServer.bindTo(builder).build();
		this.restClient = builder.build();
		this.store = OpenArchVectorStore.builder(this.restClient, new FixedEmbeddingModel())
			.collection("books")
			.build();
	}

	@Test
	void initializeSchemaCreatesOnlyMissingFolders() {
		OpenArchVectorStore initializing = OpenArchVectorStore.builder(this.restClient, new FixedEmbeddingModel())
			.basePath("/apps/spring-ai")
			.initializeSchema(true)
			.build();
		this.server.expect(requestTo(URL + "/api/documents/path/apps"))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess("{\"sys_id\":\"f1\"}", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/documents/path/apps/spring-ai"))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withStatus(HttpStatus.NOT_FOUND));
		this.server.expect(requestTo(URL + "/api/documents/path/apps?enforceSysName=true"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(jsonPath("$.sys_name").value("spring-ai"))
			.andRespond(withSuccess("{\"sys_id\":\"f2\"}", MediaType.APPLICATION_JSON));
		initializing.afterPropertiesSet();
		this.server.verify();
	}

	@Test
	void addCreatesParentThenEmbeddingsChild() {
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1"))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withStatus(HttpStatus.NOT_FOUND));
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai?enforceSysName=true"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(jsonPath("$.sys_name").value("doc-1"))
			.andExpect(jsonPath("$.sys_mixinTypes[0]").value("CinRemote"))
			.andExpect(jsonPath("$.cin_sourceId").value("spring-ai:books"))
			.andExpect(jsonPath("$.cin_ingestProperties.author").value("ana"))
			.andRespond(withSuccess("{\"sys_id\":\"p1\"}", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/upload/create"))
			.andRespond(withSuccess("{\"id\":\"u1\"}", MediaType.APPLICATION_JSON));
		this.server
			.expect(requestTo(URL + "/api/upload?id=u1&fileName=embeddings.parquet&mimeType=application/x-parquet"))
			.andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
			.andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/documents/p1?enforceSysName=true"))
			.andExpect(jsonPath("$.sys_primaryType").value("SysEmbeddings"))
			.andExpect(jsonPath("$.sys_name").value("_e_spring-ai"))
			.andExpect(jsonPath("$.sysemb_embeddings.uploadId").value("u1"))
			.andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/query/waitForFullTextSearchIndexing?refresh=true&timeout=30"))
			.andRespond(withSuccess());

		this.store.add(List.of(Document.builder().id("doc-1").text("hello").metadata("author", "ana").build()));

		this.server.verify();
	}

	@Test
	void similaritySearchJoinsHitsWithParentMetadata() {
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andExpect(jsonPath("$.embeddingType").value("spring-ai"))
			.andExpect(jsonPath("$.limit").value(2))
			.andExpect(jsonPath("$.chunkFTS").doesNotExist())
			.andExpect(jsonPath("$.query").value("SELECT * FROM SysFile WHERE cin_sourceId = 'spring-ai:books'"
					+ " AND (cin_ingestProperties.author = 'ana')"))
			.andRespond(withSuccess("""
					{"embeddings": [
					  {"sysembed_docId": "p1", "sysembed_text": "hello", "sysembed_score": 0.9, "sysembed_vector": [0.2, 0.4]},
					  {"sysembed_docId": "p2", "sysembed_text": "low", "sysembed_score": 0.1, "sysembed_vector": [0.2, -0.1]}
					]}
					""", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/query"))
			.andExpect(jsonPath("$.query").value("SELECT * FROM SysFile WHERE cin_sourceId = 'spring-ai:books'"
					+ " AND (sys_id = 'p1')"))
			.andRespond(withSuccess("""
					{"documents": [
					  {"sys_id": "p1", "cin_id": "doc-1", "cin_ingestProperties": {"author": "ana"}}
					]}
					""", MediaType.APPLICATION_JSON));

		List<Document> results = this.store.similaritySearch(SearchRequest.builder()
			.query("hi")
			.topK(2)
			.similarityThreshold(0.5)
			.filterExpression("author == 'ana'")
			.build());

		assertThat(results).singleElement().satisfies(doc -> {
			assertThat(doc.getId()).isEqualTo("doc-1");
			assertThat(doc.getText()).isEqualTo("hello");
			// Cosine of [0.1, 0.2] (padded to 1024) and [0.2, 0.4]; the engine score is metadata.
			assertThat(doc.getScore()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
			assertThat((Double) doc.getMetadata().get("distance")).isCloseTo(0.0, org.assertj.core.data.Offset.offset(1e-6));
			assertThat(doc.getMetadata()).containsEntry(OpenArchVectorStore.ENGINE_SCORE_METADATA_KEY, 0.9);
			assertThat(doc.getMetadata()).containsEntry("author", "ana");
		});
		this.server.verify();
	}

	@Test
	void hybridSearchSendsTheQueryTextAsKeywordsAndKeepsCosineScores() {
		OpenArchVectorStore hybrid = OpenArchVectorStore.builder(this.restClient, new FixedEmbeddingModel())
			.collection("books")
			.hybridSearch(true)
			.build();
		// RRF scores are small, but the threshold applies to the cosine similarity.
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andExpect(jsonPath("$.chunkFTS").value("invoice ZX-42"))
			.andRespond(withSuccess("""
					{"embeddings": [
					  {"sysembed_docId": "p1", "sysembed_text": "ZX-42", "sysembed_score": 0.0328, "sysembed_vector": [0.1, 0.2]},
					  {"sysembed_docId": "p2", "sysembed_text": "far", "sysembed_score": 0.0161, "sysembed_vector": [-0.2, 0.1]}
					]}
					""", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/query"))
			.andRespond(withSuccess("""
					{"documents": [{"sys_id": "p1", "cin_id": "doc-1", "cin_ingestProperties": {}}]}
					""", MediaType.APPLICATION_JSON));

		List<Document> results = hybrid.similaritySearch(
				SearchRequest.builder().query("invoice ZX-42").topK(5).similarityThreshold(0.5).build());

		assertThat(results).singleElement().satisfies(doc -> {
			assertThat(doc.getScore()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
			assertThat(doc.getMetadata()).containsEntry(OpenArchVectorStore.ENGINE_SCORE_METADATA_KEY, 0.0328);
		});
		this.server.verify();
	}

	@Test
	void withoutPassageVectorsAVectorScoreConvertsForUnitVectors() {
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andRespond(withSuccess("""
					{"embeddings": [{"sysembed_docId": "p1", "sysembed_text": "hello", "sysembed_score": 0.5}]}
					""", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/query"))
			.andRespond(withSuccess("""
					{"documents": [{"sys_id": "p1", "cin_id": "doc-1", "cin_ingestProperties": {}}]}
					""", MediaType.APPLICATION_JSON));

		// score 1 / (1 + d2) = 0.5 means d2 = 1, so cos = 1 - d2 / 2 = 0.5.
		assertThat(this.store.similaritySearch(SearchRequest.builder().query("hi").topK(1).build()))
			.singleElement()
			.satisfies(doc -> assertThat(doc.getScore()).isCloseTo(0.5, org.assertj.core.data.Offset.offset(1e-9)));
		this.server.verify();
	}

	@Test
	void hybridSearchWithoutPassageVectorsFails() {
		OpenArchVectorStore hybrid = OpenArchVectorStore.builder(this.restClient, new FixedEmbeddingModel())
			.hybridSearch(true)
			.build();
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andRespond(withSuccess("""
					{"embeddings": [{"sysembed_docId": "p1", "sysembed_text": "hello", "sysembed_score": 0.03}]}
					""", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> hybrid.similaritySearch(SearchRequest.builder().query("hi").build()))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("passage vector");
	}

	@Test
	void addWritesReadersIntoTheAclAndNotIntoTheMetadata() {
		expectLookup("user", "alice", "[{\"id\":\"u-alice\",\"username\":\"alice\"}]");
		// The user lookup matches parts of names: "hr" finds "christa", which is not "hr".
		expectLookup("user", "hr", "[{\"id\":\"u-christa\",\"username\":\"christa\"}]");
		expectLookup("group", "hr", "[{\"id\":\"g-hr\",\"name\":\"hr\"}]");
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1"))
			.andRespond(withStatus(HttpStatus.NOT_FOUND));
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai?enforceSysName=true"))
			.andExpect(jsonPath("$.sys_acl.length()").value(2))
			.andExpect(jsonPath("$.sys_acl[0].user.id").value("u-alice"))
			.andExpect(jsonPath("$.sys_acl[0].permission").value("Read"))
			.andExpect(jsonPath("$.sys_acl[0].granted").value(true))
			.andExpect(jsonPath("$.sys_acl[1].group.id").value("g-hr"))
			.andExpect(jsonPath("$.cin_ingestProperties.author").value("ana"))
			.andExpect(jsonPath("$.cin_ingestProperties.openarch_readers").doesNotExist())
			.andExpect(jsonPath("$.cin_ingestPropertyNames.length()").value(1))
			.andRespond(withSuccess("{\"sys_id\":\"p1\"}", MediaType.APPLICATION_JSON));
		expectEmbeddingsChildAndIndexWait();

		this.store.add(List.of(Document.builder()
			.id("doc-1")
			.text("hello")
			.metadata("author", "ana")
			.metadata(OpenArchVectorStore.READERS_METADATA_KEY, List.of("alice", "hr", "alice"))
			.build()));

		this.server.verify();
	}

	@Test
	void readersOnlyKeepsTheStoreAccountAndBlocksTheFolderGrants() {
		OpenArchVectorStore readersOnly = OpenArchVectorStore.builder(this.restClient, new FixedEmbeddingModel())
			.collection("books")
			.readersOnly(true)
			.accountName("springai")
			.build();
		expectLookup("user", "alice", "[{\"id\":\"u-alice\",\"username\":\"alice\"}]");
		expectLookup("user", "springai", "[{\"id\":\"u-store\",\"username\":\"springai\"}]");
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1"))
			.andRespond(withStatus(HttpStatus.NOT_FOUND));
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai?enforceSysName=true"))
			.andExpect(jsonPath("$.sys_acl.length()").value(3))
			.andExpect(jsonPath("$.sys_acl[0].user.id").value("u-alice"))
			.andExpect(jsonPath("$.sys_acl[1].user.id").value("u-store"))
			.andExpect(jsonPath("$.sys_acl[1].permission").value("Everything"))
			.andExpect(jsonPath("$.sys_acl[2].user.id").value("__Everyone__"))
			.andExpect(jsonPath("$.sys_acl[2].permission").value("Everything"))
			.andExpect(jsonPath("$.sys_acl[2].granted").value(false))
			.andRespond(withSuccess("{\"sys_id\":\"p1\"}", MediaType.APPLICATION_JSON));
		expectEmbeddingsChildAndIndexWait();

		readersOnly.add(List.of(Document.builder()
			.id("doc-1")
			.text("hello")
			.metadata(OpenArchVectorStore.READERS_METADATA_KEY, " alice , ")
			.build()));

		this.server.verify();
	}

	@Test
	void addWithoutReadersKeepsTheFolderAcl() {
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1"))
			.andRespond(withStatus(HttpStatus.NOT_FOUND));
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai?enforceSysName=true"))
			.andExpect(jsonPath("$.sys_acl").doesNotExist())
			.andRespond(withSuccess("{\"sys_id\":\"p1\"}", MediaType.APPLICATION_JSON));
		expectEmbeddingsChildAndIndexWait();

		this.store.add(List.of(Document.builder().id("doc-1").text("hello").build()));

		this.server.verify();
	}

	@Test
	void unknownReaderFailsBeforeAnythingIsWritten() {
		expectLookup("user", "nobody", "[]");
		expectLookup("group", "nobody", "[]");

		assertThatThrownBy(() -> this.store.add(List.of(Document.builder()
			.id("doc-1")
			.text("hello")
			.metadata(OpenArchVectorStore.READERS_METADATA_KEY, List.of("nobody"))
			.build()))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nobody");

		this.server.verify();
	}

	@Test
	void missingManageSecurityGivesAClearError() {
		expectLookup("user", "alice", "[{\"id\":\"u-alice\",\"username\":\"alice\"}]");
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1"))
			.andRespond(withStatus(HttpStatus.NOT_FOUND));
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai?enforceSysName=true"))
			.andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
				.body("{\"status\":403,\"message\":\"Privilege 'ManageSecurity' is not granted to 'u-store'\"}"));

		assertThatThrownBy(() -> this.store.add(List.of(Document.builder()
			.id("doc-1")
			.text("hello")
			.metadata(OpenArchVectorStore.READERS_METADATA_KEY, "alice")
			.build()))).isInstanceOf(IllegalStateException.class).hasMessageContaining("Everything");

		this.server.verify();
	}

	@Test
	void readersOnlyNeedsTheAccountName() {
		assertThatThrownBy(() -> OpenArchVectorStore.builder(this.restClient, new FixedEmbeddingModel())
			.readersOnly(true)
			.build()).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("accountName");
	}

	@Test
	void upsertReplacesAnExistingDocumentInPlace() {
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1"))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess("""
					{"sys_id": "p1", "sys_acl": [{"user": {"id": "u-old"}, "permission": "Read", "granted": true}]}
					""", MediaType.APPLICATION_JSON));
		// No delete: the parent gets the new metadata, and the old readers go (back to the folder ACL).
		this.server.expect(requestTo(URL + "/api/documents/p1"))
			.andExpect(method(HttpMethod.PUT))
			.andExpect(jsonPath("$.cin_ingestProperties.author").value("bea"))
			.andExpect(jsonPath("$.sys_acl.length()").value(0))
			.andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/documents/path/spring-ai/doc-1/_e_spring-ai"))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess("{\"sys_id\":\"c1\"}", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/upload/create"))
			.andRespond(withSuccess("{\"id\":\"u2\"}", MediaType.APPLICATION_JSON));
		this.server
			.expect(requestTo(URL + "/api/upload?id=u2&fileName=embeddings.parquet&mimeType=application/x-parquet"))
			.andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/documents/c1"))
			.andExpect(method(HttpMethod.PUT))
			.andExpect(jsonPath("$.sysemb_embeddings.uploadId").value("u2"))
			.andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/query/waitForFullTextSearchIndexing?refresh=true&timeout=30"))
			.andRespond(withSuccess());

		this.store.upsert(List.of(new org.springframework.ai.vectorstore.EmbeddedDocument(
				Document.builder().id("doc-1").text("new").metadata("author", "bea").build(), new float[] { 0.3f, 0.4f })));

		this.server.verify();
	}

	@Test
	void searchWithAReadyQueryEmbeddingSkipsTheEmbeddingModel() {
		OpenArchVectorStore store = OpenArchVectorStore.builder(this.restClient, new NoEmbeddingModel()).build();
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andExpect(jsonPath("$.vector.length()").value(1024))
			.andExpect(jsonPath("$.vector[0]").value(0.5))
			.andExpect(jsonPath("$.vector[2]").value(0.0))
			.andRespond(withSuccess("{\"embeddings\": []}", MediaType.APPLICATION_JSON));

		assertThat(store.similaritySearch(new float[] { 0.5f, 0.25f }, SearchRequest.builder().query("hi").build()))
			.isEmpty();
		this.server.verify();
	}

	/** Fails on every call: the test must not embed anything. */
	static final class NoEmbeddingModel implements EmbeddingModel {

		@Override
		public EmbeddingResponse call(EmbeddingRequest request) {
			throw new AssertionError("no embedding call expected");
		}

		@Override
		public float[] embed(Document document) {
			throw new AssertionError("no embedding call expected");
		}

		@Override
		public int dimensions() {
			return 2;
		}

	}

	private void expectLookup(String kind, String name, String json) {
		this.server.expect(requestTo(URL + "/api/" + kind + "?name=" + name))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
	}

	private void expectEmbeddingsChildAndIndexWait() {
		this.server.expect(requestTo(URL + "/api/upload/create"))
			.andRespond(withSuccess("{\"id\":\"u1\"}", MediaType.APPLICATION_JSON));
		this.server
			.expect(requestTo(URL + "/api/upload?id=u1&fileName=embeddings.parquet&mimeType=application/x-parquet"))
			.andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/documents/p1?enforceSysName=true")).andRespond(withSuccess());
		this.server.expect(requestTo(URL + "/api/query/waitForFullTextSearchIndexing?refresh=true&timeout=30"))
			.andRespond(withSuccess());
	}

	/** Returns the same two-dimension vector for every input. */
	static final class FixedEmbeddingModel implements EmbeddingModel {

		@Override
		public EmbeddingResponse call(EmbeddingRequest request) {
			List<Embedding> embeddings = new java.util.ArrayList<>();
			for (int i = 0; i < request.getInstructions().size(); i++) {
				embeddings.add(new Embedding(new float[] { 0.1f, 0.2f }, i));
			}
			return new EmbeddingResponse(embeddings);
		}

		@Override
		public float[] embed(Document document) {
			return new float[] { 0.1f, 0.2f };
		}

		@Override
		public int dimensions() {
			return 2;
		}

	}

}
