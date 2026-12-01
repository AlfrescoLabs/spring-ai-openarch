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

import java.util.List;
import java.util.function.Supplier;

import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionTextParser;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Spring AI {@link DocumentRetriever} over an {@link OpenArchVectorStore}, for
 * {@code RetrievalAugmentationAdvisor} (modular RAG).
 *
 * <p>Each query is one search of the store: one embeddings query to the engine, vector only or
 * hybrid (vector plus keywords, fused by the engine) as the store is configured, plus the call
 * that reads the parent metadata. The store computes cosine scores, so
 * {@code similarityThreshold} means the same in both modes.</p>
 *
 * <h2>End users</h2>
 * <p>When the query context holds an {@link OpenArchUser} under
 * {@link OpenArchIdentity#CONTEXT_KEY}, the search runs as that user, so Hyland OpenArch returns
 * only what the user may read. The context travels with the query to the retrieval thread, so this
 * works with any executor.</p>
 *
 * <h2>Filters</h2>
 * <p>The filter of this retriever and a filter from the request are combined with AND. A request
 * sets its filter in the query context under {@link #FILTER_EXPRESSION}, as a
 * {@link Filter.Expression} or as filter text, for example with
 * {@code .advisors(a -> a.param(OpenArchDocumentRetriever.FILTER_EXPRESSION, "year >= 2026"))}.
 * Unlike {@link VectorStoreDocumentRetriever}, where the request filter replaces the configured
 * one, a request can only narrow the results, never widen them. The store scope (its collection)
 * always applies.</p>
 */
public final class OpenArchDocumentRetriever implements DocumentRetriever {

	/** Query context key of the request filter, the same key as {@link VectorStoreDocumentRetriever}. */
	public static final String FILTER_EXPRESSION = VectorStoreDocumentRetriever.FILTER_EXPRESSION;

	private final OpenArchVectorStore vectorStore;

	private final int topK;

	private final double similarityThreshold;

	private final Supplier<Filter.Expression> filterExpression;

	private OpenArchDocumentRetriever(Builder builder) {
		this.vectorStore = builder.vectorStore;
		this.topK = builder.topK;
		this.similarityThreshold = builder.similarityThreshold;
		this.filterExpression = builder.filterExpression;
	}

	public static Builder builder(OpenArchVectorStore vectorStore) {
		return new Builder(vectorStore);
	}

	@Override
	public List<Document> retrieve(Query query) {
		Assert.notNull(query, "query must not be null");
		SearchRequest.Builder request = SearchRequest.builder()
			.query(query.text())
			.topK(this.topK)
			.similarityThreshold(this.similarityThreshold);
		Filter.Expression filter = and(this.filterExpression.get(), requestFilter(query));
		if (filter != null) {
			request.filterExpression(filter);
		}
		SearchRequest search = request.build();
		// Retrieval may run on another thread than the request: the user comes with the query.
		if (query.context().get(OpenArchIdentity.CONTEXT_KEY) instanceof OpenArchUser user) {
			return OpenArchIdentity.callAs(user, () -> this.vectorStore.similaritySearch(search));
		}
		return this.vectorStore.similaritySearch(search);
	}

	private static Filter.Expression requestFilter(Query query) {
		Object value = query.context().get(FILTER_EXPRESSION);
		if (value instanceof Filter.Expression expression) {
			return expression;
		}
		if (value != null && StringUtils.hasText(value.toString())) {
			return new FilterExpressionTextParser().parse(value.toString());
		}
		return null;
	}

	private static Filter.Expression and(Filter.Expression left, Filter.Expression right) {
		if (left == null) {
			return right;
		}
		if (right == null) {
			return left;
		}
		return new Filter.Expression(Filter.ExpressionType.AND, new Filter.Group(left), new Filter.Group(right));
	}

	public static final class Builder {

		private final OpenArchVectorStore vectorStore;

		private int topK = SearchRequest.DEFAULT_TOP_K;

		private double similarityThreshold = SearchRequest.SIMILARITY_THRESHOLD_ACCEPT_ALL;

		private Supplier<Filter.Expression> filterExpression = () -> null;

		private Builder(OpenArchVectorStore vectorStore) {
			Assert.notNull(vectorStore, "vectorStore must not be null");
			this.vectorStore = vectorStore;
		}

		/** Number of documents to return. */
		public Builder topK(int topK) {
			Assert.isTrue(topK > 0, "topK must be greater than 0");
			this.topK = topK;
			return this;
		}

		/** Minimum cosine similarity, from 0 to 1. */
		public Builder similarityThreshold(double similarityThreshold) {
			Assert.isTrue(similarityThreshold >= 0.0, "similarityThreshold must be equal to or greater than 0.0");
			this.similarityThreshold = similarityThreshold;
			return this;
		}

		/** A filter for every query. A request filter is added to it with AND. */
		public Builder filterExpression(Filter.Expression filterExpression) {
			return filterExpression(() -> filterExpression);
		}

		/** A filter computed for each query, for example from the current request. */
		public Builder filterExpression(Supplier<Filter.Expression> filterExpression) {
			Assert.notNull(filterExpression, "filterExpression must not be null");
			this.filterExpression = filterExpression;
			return this;
		}

		public OpenArchDocumentRetriever build() {
			return new OpenArchDocumentRetriever(this);
		}

	}

}
