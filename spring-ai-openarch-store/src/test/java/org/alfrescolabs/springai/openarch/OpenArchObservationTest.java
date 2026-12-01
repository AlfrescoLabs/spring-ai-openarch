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

import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import org.junit.jupiter.api.Test;

import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenArchObservationTest {

	private static final String URL = "http://openarch";

	private static final String QUERY = "what is my salary";

	@Test
	void aSearchSpanHasTheSearchFactsButNotTheQuestion() {
		TestObservationRegistry registry = search(OpenArchVectorStore.builder(client(), model()).hybridSearch(true));

		TestObservationRegistryAssert.assertThat(registry)
			.hasObservationWithNameEqualTo("db.vector.client.operation")
			.that()
			.hasLowCardinalityKeyValue("openarch.search.mode", "hybrid")
			.hasLowCardinalityKeyValue("openarch.search.identity", "end-user")
			.hasHighCardinalityKeyValue("openarch.engine.calls", "2")
			.hasHighCardinalityKeyValue("openarch.search.hits", "1")
			.hasHighCardinalityKeyValue("openarch.search.results", "1")
			.doesNotHaveHighCardinalityKeyValueWithKey("db.vector.query.content");
	}

	@Test
	void theQuestionIsRecordedOnlyWhenAsked() {
		TestObservationRegistry registry = search(OpenArchVectorStore.builder(client(), model())
			.customObservationConvention(new OpenArchObservationConvention(true)));

		TestObservationRegistryAssert.assertThat(registry)
			.hasObservationWithNameEqualTo("db.vector.client.operation")
			.that()
			.hasLowCardinalityKeyValue("openarch.search.mode", "vector")
			.hasHighCardinalityKeyValue("db.vector.query.content", QUERY);
	}

	private MockRestServiceServer server;

	private RestClient.Builder builder;

	private RestClient client() {
		this.builder = RestClient.builder().baseUrl(URL);
		this.server = MockRestServiceServer.bindTo(this.builder).build();
		return this.builder.build();
	}

	private static OpenArchVectorStoreTest.FixedEmbeddingModel model() {
		return new OpenArchVectorStoreTest.FixedEmbeddingModel();
	}

	private TestObservationRegistry search(OpenArchVectorStore.Builder storeBuilder) {
		TestObservationRegistry registry = TestObservationRegistry.create();
		OpenArchVectorStore store = storeBuilder.observationRegistry(registry).build();
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andRespond(withSuccess("""
					{"embeddings": [{"sysembed_docId": "p1", "sysembed_text": "x", "sysembed_score": 0.03, "sysembed_vector": [0.1, 0.2]}]}
					""", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo(URL + "/api/query"))
			.andRespond(withSuccess("""
					{"documents": [{"sys_id": "p1", "cin_id": "doc-1", "cin_ingestProperties": {}}]}
					""", MediaType.APPLICATION_JSON));
		OpenArchIdentity.callAs(OpenArchUser.of("alice", "pw"),
				() -> store.similaritySearch(SearchRequest.builder().query(QUERY).build()));
		this.server.verify();
		return registry;
	}

}
