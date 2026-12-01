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

import org.alfrescolabs.springai.openarch.OpenArchIdentity;
import org.alfrescolabs.springai.openarch.OpenArchUser;
import org.alfrescolabs.springai.openarch.OpenArchVectorStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.client.ChatClientBuilderCustomizer;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenArchEngineLoginTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(OpenArchVectorStoreAutoConfiguration.class))
		.withUserConfiguration(OpenArchVectorStoreAutoConfigurationTest.EmbeddingConfig.class);

	@AfterEach
	void clearContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void theProviderAcceptsALoginThatTheEngineAccepts() {
		RestClient.Builder builder = RestClient.builder().baseUrl("http://openarch");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("http://openarch/api/user?name=alice"))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Basic " + HttpHeaders.encodeBasicAuth("alice", "pw", null)))
			.andRespond(withSuccess());
		server.expect(requestTo("http://openarch/api/user?name=alice")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
		OpenArchAuthenticationProvider provider = new OpenArchAuthenticationProvider(builder.build());

		Authentication ok = provider.authenticate(UsernamePasswordAuthenticationToken.unauthenticated("alice", "pw"));
		assertThat(ok.isAuthenticated()).isTrue();
		assertThat(ok.getPrincipal()).isEqualTo(OpenArchUser.of("alice", "pw"));
		assertThat(ok.getCredentials()).isNull();
		assertThatThrownBy(() -> provider.authenticate(UsernamePasswordAuthenticationToken.unauthenticated("alice", "bad")))
			.isInstanceOf(BadCredentialsException.class);
		server.verify();
	}

	@Test
	void theAdvisorCopiesTheLoggedInUserIntoTheContext() {
		OpenArchUser alice = OpenArchUser.of("alice", "pw");
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(alice, null));
		OpenArchUserAdvisor advisor = new OpenArchUserAdvisor(OpenArchAuthenticationProvider::currentUser);

		ChatClientRequest request = ChatClientRequest.builder().prompt(new Prompt("hi")).build();
		assertThat(advisor.before(request, null).context()).containsEntry(OpenArchIdentity.CONTEXT_KEY, alice);

		SecurityContextHolder.clearContext();
		assertThat(advisor.before(request, null).context()).doesNotContainKey(OpenArchIdentity.CONTEXT_KEY);
	}

	@Test
	void engineLoginRegistersTheLoginCheckAndRequiresAUser() {
		this.runner.withPropertyValues("spring.ai.vectorstore.openarch.identity=engine-login").run(context -> {
			assertThat(context).hasSingleBean(AuthenticationProvider.class)
				.hasSingleBean(OpenArchUserSource.class)
				.hasSingleBean(ChatClientBuilderCustomizer.class);
			OpenArchVectorStore store = context.getBean(OpenArchVectorStore.class);
			assertThatThrownBy(() -> store.similaritySearch(SearchRequest.builder().query("hi").build()))
				.isInstanceOf(IllegalStateException.class);
		});
	}

	@Test
	void serviceModeAddsNothing() {
		this.runner.run(context -> assertThat(context).doesNotHaveBean(AuthenticationProvider.class)
			.doesNotHaveBean(OpenArchUserSource.class)
			.doesNotHaveBean(ChatClientBuilderCustomizer.class));
	}

	@Test
	void engineLoginNeedsSpringSecurity() {
		this.runner.withPropertyValues("spring.ai.vectorstore.openarch.identity=engine-login")
			.withClassLoader(new FilteredClassLoader(AuthenticationProvider.class))
			.run(context -> assertThat(context).hasFailed()
				.getFailure()
				.hasRootCauseMessage("spring.ai.vectorstore.openarch.identity=engine-login needs Spring Security on the classpath"));
	}

	@Test
	void theLoggedInUserIsTheUserOfTheSearch() {
		SecurityContextHolder.getContext()
			.setAuthentication(new TestingAuthenticationToken(OpenArchUser.of("bob", "pw"), null));
		assertThat(OpenArchAuthenticationProvider.currentUser()).extracting(OpenArchUser::getUsername).isEqualTo("bob");
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("plain", null, List.of()));
		assertThat(OpenArchAuthenticationProvider.currentUser()).isNull();
	}

}
