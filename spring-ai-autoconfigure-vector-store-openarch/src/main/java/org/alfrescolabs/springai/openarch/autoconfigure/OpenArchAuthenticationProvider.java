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

import org.alfrescolabs.springai.openarch.OpenArchUser;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Checks a user name and password against Hyland OpenArch. On success, the principal of the
 * authentication is an {@link OpenArchUser}, so later searches can run as that user.
 *
 * <p>The password stays in the principal for the whole session, because every engine call of
 * the user needs it (the engine accepts HTTP Basic only). Keep sessions in memory: a session
 * store such as Redis or JDBC would write the password out.</p>
 */
public class OpenArchAuthenticationProvider implements AuthenticationProvider {

	private final RestClient restClient;

	/**
	 * @param restClient a client with the engine base URL and the {@code HXCS-REPOSITORY}
	 * header, and no credentials
	 */
	public OpenArchAuthenticationProvider(RestClient restClient) {
		this.restClient = restClient;
	}

	@Override
	public Authentication authenticate(Authentication authentication) {
		String username = authentication.getName();
		String password = (authentication.getCredentials() != null) ? authentication.getCredentials().toString() : "";
		try {
			// Any call that needs a login works; a user lookup is cheap and allowed for every user.
			this.restClient.get()
				.uri("/api/user?name={name}", username)
				.headers(headers -> headers.setBasicAuth(username, password))
				.retrieve()
				.toBodilessEntity();
		}
		catch (HttpClientErrorException.Unauthorized ex) {
			throw new BadCredentialsException("Hyland OpenArch rejected the user name or password");
		}
		catch (RestClientException ex) {
			throw new AuthenticationServiceException("Hyland OpenArch could not check the login", ex);
		}
		UsernamePasswordAuthenticationToken result = UsernamePasswordAuthenticationToken
			.authenticated(OpenArchUser.of(username, password), null, List.of());
		result.setDetails(authentication.getDetails());
		return result;
	}

	@Override
	public boolean supports(Class<?> authentication) {
		return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
	}

	/** The {@link OpenArchUser} of the current security context, or {@code null}. */
	public static OpenArchUser currentUser() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		return (authentication != null && authentication.getPrincipal() instanceof OpenArchUser user) ? user : null;
	}

}
