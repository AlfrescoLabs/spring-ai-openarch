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
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenArchDocumentRetrieverTest {

	private static final String URL = "http://openarch";

	private static final String SCOPE = "SELECT * FROM SysFile WHERE cin_sourceId = 'spring-ai:books'";

	private MockRestServiceServer server;

	private OpenArchVectorStore store;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder().baseUrl(URL);
		this.server = MockRestServiceServer.bindTo(builder).build();
		this.store = OpenArchVectorStore.builder(builder.build(), new OpenArchVectorStoreTest.FixedEmbeddingModel())
			.collection("books")
			.build();
	}

	@Test
	void sendsTopKAndNoFilterByDefault() {
		expectSearch(SCOPE, 4);

		assertThat(OpenArchDocumentRetriever.builder(this.store).build().retrieve(new Query("hi"))).isEmpty();
		this.server.verify();
	}

	@Test
	void aRequestFilterNarrowsTheConfiguredFilter() {
		OpenArchDocumentRetriever retriever = OpenArchDocumentRetriever.builder(this.store)
			.topK(3)
			.filterExpression(new FilterExpressionBuilder().eq("dept", "hr").build())
			.build();
		expectSearch(SCOPE + " AND ((cin_ingestProperties.dept = 'hr') AND (cin_ingestProperties.year >= 2026))", 3);

		retriever.retrieve(Query.builder()
			.text("hi")
			.context(Map.of(OpenArchDocumentRetriever.FILTER_EXPRESSION, "year >= 2026"))
			.build());
		this.server.verify();
	}

	@Test
	void aRequestFilterAloneApplies() {
		expectSearch(SCOPE + " AND (cin_ingestProperties.dept = 'it')", 4);

		OpenArchDocumentRetriever.builder(this.store)
			.build()
			.retrieve(Query.builder()
				.text("hi")
				.context(Map.of(OpenArchDocumentRetriever.FILTER_EXPRESSION,
						new FilterExpressionBuilder().eq("dept", "it").build()))
				.build());
		this.server.verify();
	}

	@Test
	void rejectsBadSettings() {
		assertThatThrownBy(() -> OpenArchDocumentRetriever.builder(this.store).topK(0))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> OpenArchDocumentRetriever.builder(this.store).similarityThreshold(-0.1))
			.isInstanceOf(IllegalArgumentException.class);
	}

	private void expectSearch(String hxql, int limit) {
		this.server.expect(requestTo(URL + "/api/query/embeddings"))
			.andExpect(jsonPath("$.query").value(hxql))
			.andExpect(jsonPath("$.limit").value(limit))
			.andRespond(withSuccess("{\"embeddings\": []}", MediaType.APPLICATION_JSON));
	}

}
