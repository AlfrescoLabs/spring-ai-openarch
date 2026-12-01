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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.alfrescolabs.springai.openarch.OpenArchVectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * Loads the policies of {@code classpath:policies/<department>/} into Hyland OpenArch, as the
 * service account. Each chunk gets the readers of its department, so the engine shows it only
 * to them. Chunk ids come from the file name, so loading again replaces the documents.
 */
@Component
class PolicyIngest implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(PolicyIngest.class);

	private static final Pattern YEAR = Pattern.compile("(\\d{4})");

	private final VectorStore vectorStore;

	private final PolicyProperties properties;

	PolicyIngest(VectorStore vectorStore, PolicyProperties properties) {
		this.vectorStore = vectorStore;
		this.properties = properties;
	}

	@Override
	public void run(ApplicationArguments args) throws Exception {
		if (!this.properties.ingestOnStartup()) {
			return;
		}
		List<Document> chunks = new ArrayList<>();
		Resource[] files = new PathMatchingResourcePatternResolver().getResources("classpath:policies/*/*.md");
		for (Resource file : files) {
			String department = department(file);
			List<String> readers = this.properties.readers().get(department);
			if (readers == null) {
				throw new IllegalStateException("No readers for the department " + department + " (policy.readers)");
			}
			List<Document> parts = TokenTextSplitter.builder().withChunkSize(300).build()
				.apply(new TikaDocumentReader(file).get());
			for (int i = 0; i < parts.size(); i++) {
				String id = UUID.nameUUIDFromBytes((department + "/" + file.getFilename() + "#" + i)
					.getBytes(StandardCharsets.UTF_8)).toString();
				chunks.add(Document.builder()
					.id(id)
					.text(parts.get(i).getText())
					.metadata("department", department)
					.metadata("source", file.getFilename())
					.metadata("year", year(file.getFilename()))
					.metadata(OpenArchVectorStore.READERS_METADATA_KEY, readers)
					.build());
			}
		}
		this.vectorStore.add(chunks);
		log.info("Loaded {} chunks from {} policies", chunks.size(), files.length);
	}

	private static String department(Resource file) throws java.io.IOException {
		String path = file.getURL().getPath();
		String[] parts = path.split("/");
		return parts[parts.length - 2];
	}

	private static int year(String fileName) {
		Matcher matcher = YEAR.matcher(fileName);
		return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
	}

}
