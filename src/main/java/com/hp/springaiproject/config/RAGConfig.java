package com.hp.springaiproject.config;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Configuration
public class RAGConfig {

    @Bean
    MarkdownKnowledge markdownToVectorStore(MyMarkdownReader markdownReader,
                                             ObjectProvider<VectorStore> vectorStore) {
        var chunks = TokenTextSplitter.builder().build().apply(markdownReader.loadMarkdown());
        var store = Optional.ofNullable(vectorStore.getIfAvailable());
        store.ifPresent(index -> index.add(chunks));
        return new MarkdownKnowledge(chunks, store);
    }

    public record MarkdownKnowledge(List<Document> chunks, Optional<VectorStore> store) {
        public String contextFor(String question) {
            // 未配置向量库时，直接使用小文档的全部片段。
            return store.map(index -> index.similaritySearch(question)).orElse(chunks)
                    .stream().map(Document::getText).collect(Collectors.joining("\n\n"));
        }
    }
}
