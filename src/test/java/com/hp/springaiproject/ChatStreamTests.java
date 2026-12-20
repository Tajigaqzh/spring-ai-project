package com.hp.springaiproject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.ai.mcp.client.enabled=false", "app.console.enabled=false"})
class ChatStreamTests {
    @Value("${local.server.port}")
    int port;
    @MockitoBean
    DeepSeekChatModel model;
    @TestBean
    SessionRepository sessionRepository;

    static SessionRepository sessionRepository() {
        return InMemorySessionRepository.builder().build();
    }

    @BeforeEach
    void setUp() {
        when(model.getOptions()).thenReturn(DeepSeekChatOptions.builder().build());
    }

    @Test
    void streamsChunksAndResumesOnlyTheRequestedSession() throws Exception {
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(chunk("你好"), chunk("世界")));
        var first = post("{\"question\":\"first\"}");
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/event-stream");
        assertThat(first.body()).containsSubsequence("event:session", "event:message", "data: 你好",
                "event:message", "data: 世界", "event:done");
        String id = first.body().lines().filter(line -> line.startsWith("data:"))
                .findFirst().orElseThrow().substring(5).strip();
        UUID.fromString(id);
        post("{\"conversationId\":\"" + id + "\",\"question\":\"second\"}");
        post("{\"question\":\"other\"}");
        var prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).stream(prompts.capture());
        assertThat(prompts.getAllValues().get(1).getContents()).contains("first", "你好世界", "second");
        assertThat(prompts.getValue().getContents()).doesNotContain("你好世界");
    }

    @Test
    void rejectsBlankInputAndHidesInternalErrors() throws Exception {
        assertThat(post("{\"question\":\" \"}").statusCode()).isEqualTo(400);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.error(new IllegalStateException("private details")));
        assertThat(post("{\"question\":\"hello\"}").body()).contains("event:error")
                .doesNotContain("private details", "event:done");
    }

    private ChatResponse chunk(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private HttpResponse<String> post(String json) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat/stream"))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                .header("Accept", "text/event-stream").POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }
}
