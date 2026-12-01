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

import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.http.client.ClientHttpRequestInterceptor;

/**
 * Runs engine calls as an end user. Inside {@link #callAs(OpenArchUser, Supplier)}, every call of
 * an {@link OpenArchVectorStore} on the same thread sends that user's credentials instead of
 * the store account, so Hyland OpenArch applies that user's permissions.
 *
 * <p>The user is bound to the current thread only for the duration of the call. Retrieval in
 * {@code RetrievalAugmentationAdvisor} runs on other threads. A request can pass its user in the
 * query context under {@link #CONTEXT_KEY}, and {@link OpenArchDocumentRetriever} binds it on the
 * retrieval thread, whatever executor runs it.</p>
 */
public final class OpenArchIdentity {

	/** Query and advisor context key of the {@link OpenArchUser} to search as. */
	public static final String CONTEXT_KEY = "openarch_user";

	private static final ThreadLocal<OpenArchUser> CURRENT = new ThreadLocal<>();

	/** Replaces the store account credentials while a user is bound. */
	static final ClientHttpRequestInterceptor INTERCEPTOR = (request, body, execution) -> {
		OpenArchUser user = CURRENT.get();
		if (user != null) {
			request.getHeaders().setBasicAuth(user.getUsername(), user.getPassword());
		}
		return execution.execute(request, body);
	};

	private OpenArchIdentity() {
	}

	/** Runs the work with engine calls made as the given user. */
	public static <T> T callAs(OpenArchUser user, Supplier<T> work) {
		OpenArchUser previous = CURRENT.get();
		CURRENT.set(user);
		try {
			return work.get();
		}
		finally {
			if (previous == null) {
				CURRENT.remove();
			}
			else {
				CURRENT.set(previous);
			}
		}
	}

	/** The user bound to this thread, if any. */
	public static Optional<OpenArchUser> current() {
		return Optional.ofNullable(CURRENT.get());
	}

}
