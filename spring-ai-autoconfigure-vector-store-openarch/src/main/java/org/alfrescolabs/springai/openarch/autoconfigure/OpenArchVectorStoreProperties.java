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

import org.alfrescolabs.springai.openarch.OpenArchVectorStore;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration of the Hyland OpenArch vector store.
 */
@ConfigurationProperties(OpenArchVectorStoreProperties.PREFIX)
public class OpenArchVectorStoreProperties {

	public static final String PREFIX = "spring.ai.vectorstore.openarch";

	/** Engine URL. */
	private String url = "http://localhost:8080";

	/** Engine user (HTTP Basic). */
	private String username;

	/** Engine password (HTTP Basic). */
	private String password;

	/** Repository, sent in the HXCS-REPOSITORY header. */
	private String repositoryId = "default";

	/** Repository folder that holds the documents of this store. */
	private String basePath = OpenArchVectorStore.DEFAULT_BASE_PATH;

	/** Logical collection inside the base path. */
	private String collection = OpenArchVectorStore.DEFAULT_COLLECTION;

	/** Embedding type label: use one label per embedding model. */
	private String embeddingType = OpenArchVectorStore.DEFAULT_EMBEDDING_TYPE;

	/** Vector length of the engine index. Shorter vectors are padded with zeros. */
	private int indexDimensions = OpenArchVectorStore.DEFAULT_INDEX_DIMENSIONS;

	/** Create the base path folders on startup. */
	private boolean initializeSchema = false;

	/** Wait for the query index after each write. */
	private boolean waitForIndexing = true;

	/**
	 * Documents that name readers (metadata key {@code openarch_readers}) do not inherit the
	 * grants of the base path folder: only their readers, the store account and administrators
	 * can read them.
	 */
	private boolean readersOnly = false;

	/**
	 * Also match the query text as keywords on the passage text. The engine fuses vector and
	 * keyword results in one call.
	 */
	private boolean hybridSearch = false;

	/**
	 * Who searches: {@code service}, the store account for every search, or
	 * {@code engine-login}, the logged-in end user, whose login Hyland OpenArch checks (needs
	 * Spring Security).
	 */
	private Identity identity = Identity.SERVICE;

	/** The {@code OpenArchDocumentRetriever} bean for modular RAG. */
	private final Retriever retriever = new Retriever();

	/** Observations (traces and metrics) of the store. */
	private final Observations observations = new Observations();

	public String getUrl() {
		return this.url;
	}

	public void setUrl(String url) {
		this.url = url;
	}

	public String getUsername() {
		return this.username;
	}

	public void setUsername(String username) {
		this.username = username;
	}

	public String getPassword() {
		return this.password;
	}

	public void setPassword(String password) {
		this.password = password;
	}

	public String getRepositoryId() {
		return this.repositoryId;
	}

	public void setRepositoryId(String repositoryId) {
		this.repositoryId = repositoryId;
	}

	public String getBasePath() {
		return this.basePath;
	}

	public void setBasePath(String basePath) {
		this.basePath = basePath;
	}

	public String getCollection() {
		return this.collection;
	}

	public void setCollection(String collection) {
		this.collection = collection;
	}

	public String getEmbeddingType() {
		return this.embeddingType;
	}

	public void setEmbeddingType(String embeddingType) {
		this.embeddingType = embeddingType;
	}

	public int getIndexDimensions() {
		return this.indexDimensions;
	}

	public void setIndexDimensions(int indexDimensions) {
		this.indexDimensions = indexDimensions;
	}

	public boolean isInitializeSchema() {
		return this.initializeSchema;
	}

	public void setInitializeSchema(boolean initializeSchema) {
		this.initializeSchema = initializeSchema;
	}

	public boolean isWaitForIndexing() {
		return this.waitForIndexing;
	}

	public void setWaitForIndexing(boolean waitForIndexing) {
		this.waitForIndexing = waitForIndexing;
	}

	public boolean isReadersOnly() {
		return this.readersOnly;
	}

	public void setReadersOnly(boolean readersOnly) {
		this.readersOnly = readersOnly;
	}

	public boolean isHybridSearch() {
		return this.hybridSearch;
	}

	public void setHybridSearch(boolean hybridSearch) {
		this.hybridSearch = hybridSearch;
	}

	public Identity getIdentity() {
		return this.identity;
	}

	public void setIdentity(Identity identity) {
		this.identity = identity;
	}

	/** Who searches. */
	public enum Identity {

		/** The store account, for every search. */
		SERVICE,

		/** The logged-in end user. Logins are checked by the engine. A search with no user fails. */
		ENGINE_LOGIN

	}

	public Observations getObservations() {
		return this.observations;
	}

	/** Observation settings. */
	public static class Observations {

		/**
		 * Record the query text in each search span ({@code db.vector.query.content}). Off by
		 * default: with per-user search, these are the questions of your users.
		 */
		private boolean includeQuery = false;

		public boolean isIncludeQuery() {
			return this.includeQuery;
		}

		public void setIncludeQuery(boolean includeQuery) {
			this.includeQuery = includeQuery;
		}

	}

	public Retriever getRetriever() {
		return this.retriever;
	}

	/** Settings of the {@code OpenArchDocumentRetriever} bean. */
	public static class Retriever {

		/** Create the retriever bean. Needs {@code spring-ai-rag} on the classpath. */
		private boolean enabled = false;

		/** Number of documents per query. */
		private int topK = 4;

		/** Minimum cosine similarity, from 0 to 1. */
		private double similarityThreshold = 0.0;

		public boolean isEnabled() {
			return this.enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public int getTopK() {
			return this.topK;
		}

		public void setTopK(int topK) {
			this.topK = topK;
		}

		public double getSimilarityThreshold() {
			return this.similarityThreshold;
		}

		public void setSimilarityThreshold(double similarityThreshold) {
			this.similarityThreshold = similarityThreshold;
		}

	}

}
