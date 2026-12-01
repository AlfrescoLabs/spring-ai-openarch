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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.alfrescolabs.springai.openarch.OpenArchDocumentRetriever;
import org.alfrescolabs.springai.openarch.OpenArchVectorStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Per-user search with {@code identity=engine-login}: the store writes as the non-admin
 * {@code springai}, and {@code reader-a} and {@code reader-b} (from {@code docker/users.yml}) log
 * in and ask the same question. Each one gets only its own document. Needs {@code OPENARCH_URL}
 * and {@code MODEL_RUNNER_URL}.
 */
@EnabledIfEnvironmentVariable(named = "OPENARCH_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "MODEL_RUNNER_URL", matches = ".+")
class OpenArchEngineLoginLiveTest {

	private static final String URL = System.getenv("OPENARCH_URL");

	private static final String QUESTION = "How much does job level 1 earn per year?";

	private final RestClient admin = OpenArchVectorStore.restClient(URL, "admin", "password", "default");

	private String folderId;

	@AfterEach
	void cleanUp() {
		SecurityContextHolder.clearContext();
		if (this.folderId != null) {
			this.admin.delete().uri("/api/documents/{id}", this.folderId).retrieve().toBodilessEntity();
		}
	}

	@Test
	void eachUserGetsOnlyItsOwnDocument() {
		String run = UUID.randomUUID().toString().substring(0, 8);
		String folder = "it-login-" + run;
		this.folderId = createFolderForTheStore(folder);
		Map<String, Object> properties = new HashMap<>(Map.of("spring.ai.openai.base-url", System.getenv("MODEL_RUNNER_URL"),
				"spring.ai.openai.api-key", "not-needed", "spring.ai.openai.embedding.model", "ai/mxbai-embed-large",
				"spring.ai.openai.chat.model", env("CHAT_MODEL", "ai/smollm2:360M-Q4_K_M"),
				"spring.ai.openai.chat.max-tokens", "64", "spring.ai.model.image", "none",
				"spring.ai.model.audio.speech", "none", "spring.ai.model.audio.transcription", "none",
				"spring.ai.model.moderation", "none"));
		properties.putAll(Map.of("spring.ai.vectorstore.openarch.url", URL,
				"spring.ai.vectorstore.openarch.username", "springai", "spring.ai.vectorstore.openarch.password",
				"springai", "spring.ai.vectorstore.openarch.base-path", "/" + folder,
				"spring.ai.vectorstore.openarch.collection", "it-" + run,
				"spring.ai.vectorstore.openarch.embedding-type", "mxbai-embed-large",
				"spring.ai.vectorstore.openarch.identity", "engine-login",
				"spring.ai.vectorstore.openarch.hybrid-search", "true",
				"spring.ai.vectorstore.openarch.retriever.enabled", "true"));
		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(OpenArchEndToEndLiveTest.App.class)
			.web(WebApplicationType.NONE)
			.properties(properties)
			.run()) {

			// The service account writes, with a reader for each document.
			OpenArchVectorStore store = context.getBean(OpenArchVectorStore.class);
			store.add(List.of(doc("Salary bands of team A: job level 1 earns 41000 euro per year.", "reader-a"),
					doc("Salary bands of team B: job level 1 earns 52000 euro per year.", "readers-b")));

			ChatClient chat = context.getBean(ChatClient.Builder.class)
				.defaultAdvisors(RetrievalAugmentationAdvisor.builder()
					.documentRetriever(context.getBean(OpenArchDocumentRetriever.class))
					.build())
				.build();
			AuthenticationProvider login = context.getBean(AuthenticationProvider.class);

			logIn(login, "reader-a");
			assertThat(texts(chat.prompt().user(QUESTION).call().chatClientResponse())).singleElement()
				.asString()
				.contains("team A");
			// The store itself also searches as the logged-in user.
			assertThat(store.similaritySearch(SearchRequest.builder().query(QUESTION).topK(5).build()))
				.extracting(Document::getText)
				.singleElement()
				.asString()
				.contains("team A");

			logIn(login, "reader-b");
			assertThat(texts(chat.prompt().user(QUESTION).call().chatClientResponse())).singleElement()
				.asString()
				.contains("team B");

			// No login, no search: the store account is never used for a search.
			SecurityContextHolder.clearContext();
			assertThatThrownBy(() -> store.similaritySearch(SearchRequest.builder().query(QUESTION).build()))
				.isInstanceOf(IllegalStateException.class);
			assertThatThrownBy(() -> login.authenticate(UsernamePasswordAuthenticationToken.unauthenticated("reader-a", "wrong")))
				.isInstanceOf(BadCredentialsException.class);
		}
	}

	private static void logIn(AuthenticationProvider login, String user) {
		SecurityContextHolder.getContext()
			.setAuthentication(login.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(user, user)));
	}

	@SuppressWarnings("unchecked")
	private static List<String> texts(ChatClientResponse response) {
		System.out.println("rag answer: " + response.chatResponse().getResult().getOutput().getText());
		return ((List<Document>) response.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)).stream()
			.map(Document::getText)
			.toList();
	}

	/** A root folder where only administrators and the store account have rights. */
	private String createFolderForTheStore(String name) {
		List<?> users = this.admin.get().uri("/api/user?name=springai").retrieve().body(List.class);
		String springai = users.stream()
			.map(Map.class::cast)
			.filter(u -> "springai".equals(u.get("username")))
			.map(u -> (String) u.get("id"))
			.findFirst()
			.orElseThrow();
		Map<?, ?> created = this.admin.post()
			.uri("/api/documents/path/?enforceSysName=true")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("sys_primaryType", "SysFolder", "sys_name", name, "sys_acl",
					List.of(Map.of("user", Map.of("id", springai), "permission", "Everything", "granted", true))))
			.retrieve()
			.body(Map.class);
		return (String) created.get("sys_id");
	}

	private static Document doc(String text, String reader) {
		return Document.builder().text(text).metadata(OpenArchVectorStore.READERS_METADATA_KEY, List.of(reader)).build();
	}

	private static String env(String name, String fallback) {
		String value = System.getenv(name);
		return (value == null || value.isBlank()) ? fallback : value;
	}

}
