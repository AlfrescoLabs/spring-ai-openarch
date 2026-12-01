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

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.rag.Query;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenArchIdentityTest {

	private static final String URL = "http://openarch";

	private static final OpenArchUser ALICE = OpenArchUser.of("alice", "alice-pw");

	private MockRestServiceServer server;

	private RestClient.Builder builder;

	@BeforeEach
	void setUp() {
		this.builder = RestClient.builder()
			.baseUrl(URL)
			.defaultHeaders(headers -> headers.setBasicAuth("service", "service-pw"));
		this.server = MockRestServiceServer.bindTo(this.builder).build();
	}

	@Test
	void aBoundUserSearchesWithItsOwnCredentials() {
		OpenArchVectorStore store = store(false, () -> null);
		expectSearchAs("alice", "alice-pw");
		expectSearchAs("service", "service-pw");

		OpenArchIdentity.callAs(ALICE, () -> store.similaritySearch(SearchRequest.builder().query("hi").build()));
		// After the call, the store account is back.
		store.similaritySearch(SearchRequest.builder().query("hi").build());

		this.server.verify();
		assertThat(OpenArchIdentity.current()).isEmpty();
	}

	@Test
	void theUserSourceSuppliesTheUserOfTheRequest() {
		OpenArchVectorStore store = store(true, () -> ALICE);
		expectSearchAs("alice", "alice-pw");

		store.similaritySearch(SearchRequest.builder().query("hi").build());
		this.server.verify();
	}

	@Test
	void requireUserFailsWithoutAUserAndCallsNothing() {
		OpenArchVectorStore store = store(true, () -> null);

		assertThatThrownBy(() -> store.similaritySearch(SearchRequest.builder().query("hi").build()))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining(OpenArchIdentity.CONTEXT_KEY);
		this.server.verify();
	}

	@Test
	void theRetrieverSearchesAsTheUserOfTheQueryContext() {
		OpenArchVectorStore store = store(true, () -> null);
		expectSearchAs("alice", "alice-pw");

		OpenArchDocumentRetriever.builder(store)
			.build()
			.retrieve(Query.builder().text("hi").context(Map.of(OpenArchIdentity.CONTEXT_KEY, ALICE)).build());
		this.server.verify();
	}

	@Test
	void toStringHidesThePassword() {
		assertThat(ALICE.toString()).contains("alice").doesNotContain("alice-pw");
	}

	private OpenArchVectorStore store(boolean requireUser, java.util.function.Supplier<OpenArchUser> source) {
		return OpenArchVectorStore.builder(this.builder.build(), new OpenArchVectorStoreTest.FixedEmbeddingModel())
			.collection("books")
			.requireUser(requireUser)
			.userSource(source)
			.build();
	}

	private void expectSearchAs(String user, String password) {
		String basic = "Basic " + HttpHeaders.encodeBasicAuth(user, password, null);
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andExpect(header(HttpHeaders.AUTHORIZATION, basic))
			.andRespond(withSuccess("{\"embeddings\": []}", MediaType.APPLICATION_JSON));
	}

}
