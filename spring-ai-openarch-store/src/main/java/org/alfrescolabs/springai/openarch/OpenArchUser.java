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

import java.util.Objects;

import org.springframework.util.Assert;

/**
 * An end user of the application that Hyland OpenArch knows, with the password that the engine
 * checks. Searches made as this user return only what the user may read.
 *
 * <p>{@link #toString()} never shows the password.</p>
 */
public final class OpenArchUser {

	private final String username;

	private final String password;

	private OpenArchUser(String username, String password) {
		Assert.hasText(username, "username must not be empty");
		Assert.notNull(password, "password must not be null");
		this.username = username;
		this.password = password;
	}

	public static OpenArchUser of(String username, String password) {
		return new OpenArchUser(username, password);
	}

	public String getUsername() {
		return this.username;
	}

	public String getPassword() {
		return this.password;
	}

	@Override
	public boolean equals(Object other) {
		return (other instanceof OpenArchUser user) && this.username.equals(user.username)
				&& this.password.equals(user.password);
	}

	@Override
	public int hashCode() {
		return Objects.hash(this.username, this.password);
	}

	@Override
	public String toString() {
		return "OpenArchUser[" + this.username + "]";
	}

}
