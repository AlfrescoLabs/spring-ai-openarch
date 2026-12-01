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

package org.alfrescolabs.springai.samples.policy;

import java.util.List;
import java.util.regex.Pattern;

import org.alfrescolabs.springai.openarch.OpenArchDocumentRetriever;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code GET /ask?q=...&department=...}: answers from the policies that the logged-in user may
 * read. The starter runs the search as that user, so Hyland OpenArch filters the passages.
 */
@RestController
class AskController {

	private static final Pattern DEPARTMENT = Pattern.compile("[a-z]+");

	private final ChatClient chatClient;

	AskController(ChatClient.Builder chatClientBuilder, OpenArchDocumentRetriever retriever) {
		// The starter adds an advisor that passes the logged-in user to the retriever.
		this.chatClient = chatClientBuilder
			.defaultAdvisors(RetrievalAugmentationAdvisor.builder().documentRetriever(retriever).build())
			.build();
	}

	@GetMapping("/ask")
	Answer ask(@RequestParam String q, @RequestParam(required = false) String department) {
		ChatClient.ChatClientRequestSpec request = this.chatClient.prompt().user(q);
		if (department != null) {
			if (!DEPARTMENT.matcher(department).matches()) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "department must be lower-case letters");
			}
			// Narrows the search; it can never widen what the user may read.
			request = request.advisors(a -> a.param(OpenArchDocumentRetriever.FILTER_EXPRESSION,
					"department == '" + department + "'"));
		}
		ChatClientResponse response = request.call().chatClientResponse();
		return new Answer(response.chatResponse().getResult().getOutput().getText(), sources(response));
	}

	@SuppressWarnings("unchecked")
	private static List<Source> sources(ChatClientResponse response) {
		Object documents = response.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
		if (!(documents instanceof List<?> list)) {
			return List.of();
		}
		return ((List<Document>) list).stream()
			.map(d -> new Source((String) d.getMetadata().get("source"), (String) d.getMetadata().get("department"),
					d.getScore()))
			.distinct()
			.toList();
	}

	record Answer(String answer, List<Source> sources) {
	}

	record Source(String file, String department, Double score) {
	}

}
