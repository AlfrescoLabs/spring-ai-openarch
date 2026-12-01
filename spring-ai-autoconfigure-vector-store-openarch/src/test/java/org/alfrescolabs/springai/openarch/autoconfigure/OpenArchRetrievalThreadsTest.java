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

package org.alfrescolabs.springai.openarch.autoconfigure;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.alfrescolabs.springai.openarch.OpenArchDocumentRetriever;
import org.alfrescolabs.springai.openarch.OpenArchUser;
import org.alfrescolabs.springai.openarch.OpenArchVectorStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Where the end user comes from on the retrieval threads of {@code RetrievalAugmentationAdvisor}.
 */
class OpenArchRetrievalThreadsTest {

	private static final OpenArchUser ALICE = OpenArchUser.of("alice", "alice-pw");

	private static final ChatModel MODEL = new ChatModel() {
		@Override
		public ChatResponse call(Prompt prompt) {
			return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
		}
	};

	@AfterEach
	void clearContext() {
		SecurityContextHolder.clearContext();
	}

	/** Spring AI 2.1 and Spring Security 7.2 copy the security context to the default executor. */
	@Test
	void theDefaultExecutorKeepsTheSecurityContext() {
		AtomicReference<String> thread = new AtomicReference<>();
		AtomicReference<OpenArchUser> user = new AtomicReference<>();
		RetrievalAugmentationAdvisor rag = RetrievalAugmentationAdvisor.builder().documentRetriever(query -> {
			thread.set(Thread.currentThread().getName());
			user.set(OpenArchAuthenticationProvider.currentUser());
			return List.of(new Document("x"));
		}).build();
		logIn();

		ChatClient.builder(MODEL).defaultAdvisors(rag).build().prompt("q").call().content();

		assertThat(thread.get()).isNotEqualTo(Thread.currentThread().getName());
		assertThat(user.get()).isEqualTo(ALICE);
	}

	/** With an executor that does not propagate the context, the query context still carries the user. */
	@Test
	void aCustomExecutorStillSearchesAsTheUserThroughTheQueryContext() {
		RestClient.Builder builder = RestClient.builder()
			.baseUrl("http://openarch")
			.defaultHeaders(headers -> headers.setBasicAuth("service", "service-pw"));
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("http://openarch/api/query/embeddings"))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Basic " + HttpHeaders.encodeBasicAuth("alice", "alice-pw", null)))
			.andRespond(withSuccess("{\"embeddings\": []}", MediaType.APPLICATION_JSON));
		OpenArchVectorStore store = OpenArchVectorStore
			.builder(builder.build(), new OpenArchVectorStoreAutoConfigurationTest.EmbeddingConfig().embeddingModel())
			.requireUser(true)
			.userSource(OpenArchAuthenticationProvider::currentUser)
			.build();
		RetrievalAugmentationAdvisor rag = RetrievalAugmentationAdvisor.builder()
			.documentRetriever(OpenArchDocumentRetriever.builder(store).build())
			.taskExecutor(new SimpleAsyncTaskExecutor())
			.build();
		logIn();

		// Without the user advisor, the retrieval thread has no user, and the search fails closed.
		assertThatThrownBy(() -> chat(rag).prompt("q").call().content())
			.hasRootCauseInstanceOf(IllegalStateException.class);

		// With it, the user travels in the query context.
		chat(rag, new OpenArchUserAdvisor(OpenArchAuthenticationProvider::currentUser)).prompt("q").call().content();
		server.verify();
	}

	private static ChatClient chat(Advisor... advisors) {
		return ChatClient.builder(MODEL).defaultAdvisors(advisors).build();
	}

	private static void logIn() {
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(ALICE, null));
	}

}
