package com.hp.springaiproject.config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.hp.springaiproject.tool.ToolService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.core.io.ClassPathResource;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AiConfigTests {
    private final ToolService toolService = mock(ToolService.class);

    @Test
    void compactsOldTurnsAndKeepsRecentTurnsInTheNextPrompt() throws Exception {
        var model = mock(DeepSeekChatModel.class);
        when(model.getOptions()).thenReturn(DeepSeekChatOptions.builder().build());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))))));
        when(model.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("history summary")))));
        var reader = new MyMarkdownReader(new org.springframework.core.io.ClassPathResource("code.md"));
        var knowledge = new RAGConfig().markdownToVectorStore(reader,
                new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                        .getBeanProvider(org.springframework.ai.vectorstore.VectorStore.class));
        var config = new AiConfig();
        var sessions = config.sessionService(InMemorySessionRepository.builder().build());
        var runner = config.commandLineRunner(model, config.sessionMemoryAdvisor(sessions),
                config.sessionTurnAdvisor(sessions, model), knowledge, toolService,
                new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                        .getBeanProvider(org.springframework.ai.mcp.SyncMcpToolCallbackProvider.class),
                new ClassPathResource("prompt/MAIN_AGENT_SYSTEM_PROMPT_V2.md"));
        String input = IntStream.rangeClosed(1, 22).mapToObj(i -> "question " + i)
                .collect(Collectors.joining("\n", "", "\nexit\n"));
        var original = System.in;
        try {
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            runner.run();
        } finally {
            System.setIn(original);
        }
        verify(model, times(1)).call(any(Prompt.class));
        var prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(22)).stream(prompts.capture());
        assertThat(prompts.getValue().getInstructions()).extracting(message -> message.getText())
                .contains("history summary", "question 14", "question 21", "question 22")
                .doesNotContain("question 1", "question 13");
        var events = sessions.getEvents("console", EventFilter.all());
        assertThat(events).anyMatch(event -> event.getType().equals(EventType.COMPACTION))
                .anyMatch(event -> event.hasMessage() && "question 1".equals(event.getMessage().getText()));
    }

    @Test
    void secondPromptIncludesPreviousExchange() throws Exception {
        var model = mock(DeepSeekChatModel.class);
        when(model.getOptions()).thenReturn(DeepSeekChatOptions.builder().build());
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("hello"))));
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response));
        var reader = new MyMarkdownReader(new org.springframework.core.io.ClassPathResource("code.md"));
        var knowledge = new RAGConfig().markdownToVectorStore(reader,
                new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                        .getBeanProvider(org.springframework.ai.vectorstore.VectorStore.class));
        var config = new AiConfig();
        var sessions = config.sessionService(InMemorySessionRepository.builder().build());
        var runner = config.commandLineRunner(model, config.sessionMemoryAdvisor(sessions),
                config.sessionTurnAdvisor(sessions, model), knowledge, toolService,
                new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                        .getBeanProvider(org.springframework.ai.mcp.SyncMcpToolCallbackProvider.class),
                new ClassPathResource("prompt/MAIN_AGENT_SYSTEM_PROMPT_V2.md"));
        var original = System.in;
        try {
            System.setIn(new ByteArrayInputStream("first\nsecond\nexit\n".getBytes(StandardCharsets.UTF_8)));
            runner.run();
        } finally {
            System.setIn(original);
        }
        var prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).stream(prompts.capture());
        assertThat(prompts.getAllValues()).allSatisfy(prompt ->
                assertThat(prompt.getContents()).contains("你是一个软件工程助手", "齐毛毛"));
        assertThat(prompts.getValue().getInstructions()).extracting(message -> message.getText())
                .containsSubsequence("first", "hello", "second");
        verify(toolService, never()).shellCommandTool(any());
    }
}
