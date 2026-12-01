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

import io.micrometer.observation.ObservationRegistry;
import org.alfrescolabs.springai.openarch.OpenArchDocumentRetriever;
import org.alfrescolabs.springai.openarch.OpenArchObservationConvention;
import org.alfrescolabs.springai.openarch.OpenArchVectorStore;

import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.TokenCountBatchingStrategy;
import org.springframework.ai.vectorstore.SpringAIVectorStoreTypes;
import org.springframework.ai.vectorstore.observation.VectorStoreObservationConvention;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Auto-configuration of {@link OpenArchVectorStore}.
 *
 * <p>Active when {@code spring.ai.vectorstore.type} is {@code openarch} or not set. Needs an
 * {@link EmbeddingModel} bean. When the context has a {@link RestClient.Builder}, the store
 * uses a copy of it, so its customizers (timeouts, tracing) apply.</p>
 */
@AutoConfiguration
@ConditionalOnClass({ OpenArchVectorStore.class, EmbeddingModel.class, RestClient.class })
@EnableConfigurationProperties(OpenArchVectorStoreProperties.class)
@ConditionalOnProperty(name = SpringAIVectorStoreTypes.TYPE, havingValue = OpenArchVectorStoreAutoConfiguration.TYPE,
		matchIfMissing = true)
public class OpenArchVectorStoreAutoConfiguration {

	/** Value of {@code spring.ai.vectorstore.type} that selects this store. */
	public static final String TYPE = "openarch";

	@Bean
	@ConditionalOnMissingBean(BatchingStrategy.class)
	BatchingStrategy openArchBatchingStrategy() {
		return new TokenCountBatchingStrategy();
	}

	@Bean
	@ConditionalOnMissingBean
	OpenArchVectorStore openArchVectorStore(OpenArchVectorStoreProperties properties, EmbeddingModel embeddingModel,
			BatchingStrategy batchingStrategy, ObjectProvider<RestClient.Builder> restClientBuilder,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<VectorStoreObservationConvention> customObservationConvention,
			ObjectProvider<OpenArchUserSource> userSource) {

		boolean engineLogin = properties.getIdentity() == OpenArchVectorStoreProperties.Identity.ENGINE_LOGIN;
		OpenArchUserSource endUser = userSource.getIfAvailable();
		Assert.state(!engineLogin || endUser != null,
				"spring.ai.vectorstore.openarch.identity=engine-login needs Spring Security on the classpath");

		RestClient.Builder builder = restClientBuilder.getIfAvailable(RestClient::builder).clone();
		builder.baseUrl(properties.getUrl()).defaultHeaders(headers -> {
			if (StringUtils.hasText(properties.getUsername())) {
				headers.setBasicAuth(properties.getUsername(),
						(properties.getPassword() != null) ? properties.getPassword() : "");
			}
			headers.set("HXCS-REPOSITORY", properties.getRepositoryId());
		});

		return OpenArchVectorStore.builder(builder.build(), embeddingModel)
			.basePath(properties.getBasePath())
			.collection(properties.getCollection())
			.embeddingType(properties.getEmbeddingType())
			.indexDimensions(properties.getIndexDimensions())
			.initializeSchema(properties.isInitializeSchema())
			.waitForIndexing(properties.isWaitForIndexing())
			.readersOnly(properties.isReadersOnly())
			.hybridSearch(properties.isHybridSearch())
			.requireUser(engineLogin)
			.userSource((endUser != null) ? endUser : () -> null)
			.accountName(properties.getUsername())
			.batchingStrategy(batchingStrategy)
			.observationRegistry(observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP))
			.customObservationConvention(customObservationConvention.getIfAvailable(
					() -> new OpenArchObservationConvention(properties.getObservations().isIncludeQuery())))
			.build();
	}

	/** Searches as the logged-in end user, with {@code identity=engine-login}. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "org.springframework.security.authentication.AuthenticationProvider")
	@ConditionalOnProperty(prefix = OpenArchVectorStoreProperties.PREFIX, name = "identity", havingValue = "engine-login")
	static class EngineLoginConfiguration {

		@Bean
		@ConditionalOnMissingBean
		OpenArchUserSource openArchUserSource() {
			return OpenArchAuthenticationProvider::currentUser;
		}

		@Bean
		@ConditionalOnMissingBean
		OpenArchAuthenticationProvider openArchAuthenticationProvider(OpenArchVectorStoreProperties properties,
				ObjectProvider<RestClient.Builder> restClientBuilder) {
			RestClient.Builder builder = restClientBuilder.getIfAvailable(RestClient::builder).clone();
			builder.baseUrl(properties.getUrl())
				.defaultHeaders(headers -> headers.set("HXCS-REPOSITORY", properties.getRepositoryId()));
			return new OpenArchAuthenticationProvider(builder.build());
		}

		/**
		 * Adds the user to every {@code ChatClient}, so retrieval keeps it on any thread, also with
		 * an executor that does not propagate the security context.
		 */
		@Configuration(proxyBeanMethods = false)
		@ConditionalOnClass(name = "org.springframework.ai.chat.client.ChatClientBuilderCustomizer")
		static class ChatClientUserConfiguration {

			@Bean
			org.springframework.ai.chat.client.ChatClientBuilderCustomizer openArchUserChatClientCustomizer(
					OpenArchUserSource userSource) {
				OpenArchUserAdvisor advisor = new OpenArchUserAdvisor(userSource);
				return builder -> builder.defaultAdvisors(advisor);
			}

		}

	}

	/** The retriever for {@code RetrievalAugmentationAdvisor}, with {@code retriever.enabled=true}. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "org.springframework.ai.rag.retrieval.search.DocumentRetriever")
	@ConditionalOnProperty(prefix = OpenArchVectorStoreProperties.PREFIX + ".retriever", name = "enabled",
			havingValue = "true")
	static class RetrieverConfiguration {

		@Bean
		@ConditionalOnMissingBean
		OpenArchDocumentRetriever openArchDocumentRetriever(OpenArchVectorStore vectorStore,
				OpenArchVectorStoreProperties properties) {
			return OpenArchDocumentRetriever.builder(vectorStore)
				.topK(properties.getRetriever().getTopK())
				.similarityThreshold(properties.getRetriever().getSimilarityThreshold())
				.build();
		}

	}

}
