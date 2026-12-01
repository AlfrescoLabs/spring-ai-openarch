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

import io.micrometer.common.KeyValues;

import org.springframework.ai.vectorstore.observation.DefaultVectorStoreObservationConvention;
import org.springframework.ai.vectorstore.observation.VectorStoreObservationContext;

/**
 * The Spring AI vector store observation convention, without the query text by default.
 *
 * <p>The default convention of Spring AI writes the question of each search into the span
 * ({@code db.vector.query.content}). With per-user search, those are the questions of your users,
 * so this convention leaves them out unless {@code includeQuery} is on.</p>
 *
 * <p>Each search span of {@link OpenArchVectorStore} also has these keys:</p>
 * <ul>
 * <li>{@code openarch.search.mode}: {@code vector} or {@code hybrid}.</li>
 * <li>{@code openarch.search.identity}: {@code service} or {@code end-user} (never the user
 * name).</li>
 * <li>{@code openarch.engine.calls}: engine calls of the search, 1 or 2.</li>
 * <li>{@code openarch.search.hits}: passages that the engine returned.</li>
 * <li>{@code openarch.search.results}: documents after the threshold.</li>
 * </ul>
 */
public class OpenArchObservationConvention extends DefaultVectorStoreObservationConvention {

	private final boolean includeQuery;

	public OpenArchObservationConvention(boolean includeQuery) {
		this.includeQuery = includeQuery;
	}

	@Override
	protected KeyValues queryContent(KeyValues keyValues, VectorStoreObservationContext context) {
		return this.includeQuery ? super.queryContent(keyValues, context) : keyValues;
	}

}
