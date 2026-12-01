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
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks that readers written by {@code add} decide who finds a document. Runs against the
 * compose stack in {@code docker/}, with the users of {@code docker/users.yml}: the store runs as
 * the non-admin {@code springai}, and {@code reader-a} and {@code reader-b} search.
 */
@EnabledIfEnvironmentVariable(named = "OPENARCH_URL", matches = ".+")
class OpenArchReadersLiveTest {

	private static final String URL = System.getenv("OPENARCH_URL");

	private final RestClient admin = client("admin", "password");

	private final String run = UUID.randomUUID().toString().substring(0, 8);

	private final List<String> folders = new ArrayList<>();

	@AfterEach
	void deleteFolders() {
		this.folders.forEach(id -> this.admin.delete().uri("/api/documents/{id}", id).retrieve().toBodilessEntity());
	}

	@Test
	void readersDecideWhoFindsEachDocument() {
		String folder = folder("it-readers-" + this.run, "Everything");
		OpenArchVectorStore store = store("springai", folder, false);
		store.add(List.of(doc("a", "alpha", "reader-a"), doc("b", "beta", "readers-b"), doc("c", "gamma", null)));

		assertThat(ids(store("reader-a", folder, false))).containsExactly("a");
		assertThat(ids(store("reader-b", folder, false))).containsExactly("b");
		assertThat(ids(store)).containsExactlyInAnyOrder("a", "b", "c");

		// The reader names do not become metadata.
		assertThat(store.similaritySearch(SearchRequest.builder().query("alpha").topK(1).build()))
			.singleElement()
			.satisfies(d -> assertThat(d.getMetadata()).doesNotContainKey(OpenArchVectorStore.READERS_METADATA_KEY));

		// Replace keeps working: the store account still has access through the folder.
		store.add(List.of(doc("a", "delta", "reader-b")));
		assertThat(ids(store("reader-a", folder, false))).isEmpty();
		assertThat(ids(store("reader-b", folder, false))).containsExactlyInAnyOrder("a", "b");
		store.delete(List.of("a", "b", "c"));
	}

	@Test
	void readersOnlyBlocksTheFolderGrants() {
		String folder = folder("it-readers-only-" + this.run, "Everything");
		// reader-b may read everything in the folder.
		grantRead(folder, "reader-b");
		OpenArchVectorStore store = store("springai", folder, true);
		store.add(List.of(doc("d", "alpha", "reader-a"), doc("e", "beta", null)));

		assertThat(ids(store("reader-a", folder, false))).containsExactly("d");
		assertThat(ids(store("reader-b", folder, false))).containsExactly("e");
		// The store account kept its access, so it can still replace and delete.
		store.add(List.of(doc("d", "gamma", "reader-a")));
		store.delete(List.of("d", "e"));
		assertThat(ids(store)).isEmpty();
	}

	@Test
	void writingReadersNeedsManageSecurity() {
		String folder = folder("it-readers-rw-" + this.run, "ReadWrite");
		OpenArchVectorStore store = store("springai", folder, false);

		assertThatThrownBy(() -> store.add(List.of(doc("f", "alpha", "reader-a"))))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("ManageSecurity");
		// Without readers, ReadWrite is enough.
		store.add(List.of(doc("g", "alpha", null)));
		store.delete(List.of("g"));
	}

	/** A root folder that only administrators and the store account can use. */
	private String folder(String name, String storePermission) {
		Map<?, ?> created = this.admin.post()
			.uri("/api/documents/path/?enforceSysName=true")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("sys_primaryType", "SysFolder", "sys_name", name, "sys_acl",
					List.of(Map.of("user", Map.of("id", userId("springai")), "permission", storePermission, "granted",
							true))))
			.retrieve()
			.body(Map.class);
		String id = (String) created.get("sys_id");
		this.folders.add(id);
		return name;
	}

	private void grantRead(String folder, String username) {
		Map<?, ?> current = this.admin.get().uri("/api/documents/path/{name}", folder).retrieve().body(Map.class);
		List<Object> acl = new ArrayList<>((List<?>) current.get("sys_acl"));
		acl.add(Map.of("user", Map.of("id", userId(username)), "permission", "Read", "granted", true));
		this.admin.put()
			.uri("/api/documents/{id}", current.get("sys_id"))
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("sys_acl", acl))
			.retrieve()
			.toBodilessEntity();
	}

	private String userId(String username) {
		List<?> users = this.admin.get().uri("/api/user?name={name}", username).retrieve().body(List.class);
		return users.stream()
			.map(Map.class::cast)
			.filter(u -> username.equals(u.get("username")))
			.map(u -> (String) u.get("id"))
			.findFirst()
			.orElseThrow();
	}

	private OpenArchVectorStore store(String user, String folder, boolean readersOnly) {
		OpenArchVectorStore store = OpenArchVectorStore
			.builder(client(user, user.equals("springai") ? "springai" : user),
					new OpenArchVectorStoreLiveTest.KeywordEmbeddingModel())
			.basePath("/" + folder)
			.collection("it-" + this.run)
			.readersOnly(readersOnly)
			.accountName(user)
			.build();
		store.afterPropertiesSet();
		return store;
	}

	private static Document doc(String id, String text, String readers) {
		Document.Builder builder = Document.builder().id(id).text(text).metadata("kind", "test");
		if (readers != null) {
			builder.metadata(OpenArchVectorStore.READERS_METADATA_KEY, List.of(readers));
		}
		return builder.build();
	}

	private static List<String> ids(OpenArchVectorStore store) {
		return store.similaritySearch(SearchRequest.builder().query("alpha").topK(10).build())
			.stream()
			.map(Document::getId)
			.toList();
	}

	private static RestClient client(String user, String password) {
		return OpenArchVectorStore.restClient(URL, user, password, "default");
	}

}
