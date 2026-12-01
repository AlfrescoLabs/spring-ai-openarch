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

import org.alfrescolabs.springai.openarch.OpenArchIdentity;
import org.alfrescolabs.springai.openarch.OpenArchUser;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.core.Ordered;

/**
 * Copies the end user of the current request into the advisor context, under
 * {@link OpenArchIdentity#CONTEXT_KEY}. {@code RetrievalAugmentationAdvisor} passes that
 * context to {@code OpenArchDocumentRetriever}, which searches as the user on any thread. Runs
 * first, on the calling thread.
 *
 * <p>The default executor of {@code RetrievalAugmentationAdvisor} already copies the security
 * context to its threads. This advisor is the safety net for an executor without context
 * propagation.</p>
 */
public class OpenArchUserAdvisor implements BaseAdvisor {

	private final OpenArchUserSource userSource;

	public OpenArchUserAdvisor(OpenArchUserSource userSource) {
		this.userSource = userSource;
	}

	@Override
	public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
		if (request.context().containsKey(OpenArchIdentity.CONTEXT_KEY)) {
			return request;
		}
		OpenArchUser user = this.userSource.get();
		return (user == null) ? request : request.mutate().context(OpenArchIdentity.CONTEXT_KEY, user).build();
	}

	@Override
	public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
		return response;
	}

	@Override
	public int getOrder() {
		return Ordered.HIGHEST_PRECEDENCE;
	}

}
