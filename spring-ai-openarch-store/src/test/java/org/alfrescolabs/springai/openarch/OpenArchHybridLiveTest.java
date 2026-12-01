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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that hybrid search finds an exact term that vector search ranks low, and that scores
 * stay cosine similarities. Runs against a real engine ({@code OPENARCH_URL}).
 */
@EnabledIfEnvironmentVariable(named = "OPENARCH_URL", matches = ".+")
class OpenArchHybridLiveTest {

	private static final String QUESTION = "where is zx42";

	@Test
	void anExactTermWinsWithHybridSearch() {
		RestClient client = OpenArchVectorStore.restClient(System.getenv("OPENARCH_URL"), env("OPENARCH_USER", "admin"),
				env("OPENARCH_PASSWORD", "password"), "default");
		String collection = "it-hybrid-" + UUID.randomUUID().toString().substring(0, 8);
		OpenArchVectorStore vector = store(client, collection, false);
		OpenArchVectorStore hybrid = store(client, collection, true);
		vector.add(List.of(Document.builder().id("a").text("alpha report").build(),
				Document.builder().id("b").text("beta part zx42").build()));

		// The question embeds like "alpha", so vector search ranks "a" first.
		List<Document> byMeaning = vector.similaritySearch(SearchRequest.builder().query(QUESTION).topK(1).build());
		assertThat(byMeaning).extracting(Document::getId).containsExactly("a");

		// Only "b" holds the term zx42: the keyword leg lifts it to the top.
		List<Document> both = hybrid.similaritySearch(SearchRequest.builder().query(QUESTION).topK(2).build());
		both.forEach(d -> System.out.printf("hybrid id=%s score=%.4f engine=%s%n", d.getId(), d.getScore(),
				d.getMetadata().get(OpenArchVectorStore.ENGINE_SCORE_METADATA_KEY)));
		assertThat(both).extracting(Document::getId).containsExactly("b", "a");
		// Scores are cosine similarities in both modes: "a" has the same score as before.
		Document a = both.get(1);
		assertThat(a.getScore()).isCloseTo(byMeaning.get(0).getScore(), org.assertj.core.data.Offset.offset(1e-6));
		assertThat((Double) both.get(0).getMetadata().get(OpenArchVectorStore.ENGINE_SCORE_METADATA_KEY))
			.isLessThan(0.1);

		// One threshold for both modes: "b" is far from the question by meaning.
		assertThat(hybrid.similaritySearch(SearchRequest.builder().query(QUESTION).topK(2).similarityThreshold(0.5).build()))
			.extracting(Document::getId)
			.containsExactly("a");
		vector.delete(List.of("a", "b"));
	}

	private static OpenArchVectorStore store(RestClient client, String collection, boolean hybrid) {
		OpenArchVectorStore store = OpenArchVectorStore.builder(client, new TermEmbeddingModel())
			.collection(collection)
			.initializeSchema(true)
			.hybridSearch(hybrid)
			.build();
		store.afterPropertiesSet();
		return store;
	}

	private static String env(String name, String fallback) {
		String value = System.getenv(name);
		return (value == null || value.isBlank()) ? fallback : value;
	}

	/** "alpha ..." and the question share one vector, "beta ..." gets another one. */
	static final class TermEmbeddingModel implements EmbeddingModel {

		@Override
		public EmbeddingResponse call(EmbeddingRequest request) {
			List<Embedding> embeddings = new ArrayList<>();
			for (int i = 0; i < request.getInstructions().size(); i++) {
				embeddings.add(new Embedding(vector(request.getInstructions().get(i)), i));
			}
			return new EmbeddingResponse(embeddings);
		}

		@Override
		public float[] embed(Document document) {
			return vector(document.getText());
		}

		@Override
		public int dimensions() {
			return 4;
		}

		private static float[] vector(String text) {
			float[] v = new float[4];
			v[(text.startsWith("alpha") || text.equals(QUESTION)) ? 0 : text.startsWith("beta") ? 1 : 2] = 1f;
			v[3] = 0.1f;
			return v;
		}

	}

}
