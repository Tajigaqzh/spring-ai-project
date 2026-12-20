package com.hp.springaiproject.config;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "TEST_REDIS_PORT", matches = "[0-9]+")
class RedisSessionRepositoryTests {

    @Test
    void sharesHistoryAcrossRepositoryInstancesAndChecksEventVersions() {
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv("TEST_REDIS_PORT")));
        factory.afterPropertiesSet();
        var template = new StringRedisTemplate(factory);
        var writer = new RedisSessionRepository(template);
        var reader = new RedisSessionRepository(template);
        String id = "test-" + UUID.randomUUID();
        String otherId = id + "-other";
        Instant expiry = Instant.now().plusSeconds(120);
        try {
            var session = Session.builder().id(id).expiresAt(expiry).metadata("test", id).build();
            assertThat(writer.saveIfAbsent(session)).isTrue();
            assertThat(reader.saveIfAbsent(session)).isFalse();
            var first = SessionEvent.builder().sessionId(id).message(new UserMessage("你好")).build();
            writer.appendEvent(first);
            writer.appendEvent(first);
            assertThat(reader.getEventVersion(id)).isEqualTo(1);
            assertThat(reader.findEvents(id, EventFilter.all())).extracting(e -> e.getMessage().getText())
                    .containsExactly("你好");

            var second = SessionEvent.builder().sessionId(id).message(new UserMessage("继续")).build();
            assertThat(writer.appendEvents(id, List.of(second), 0)).isFalse();
            assertThat(writer.appendEvents(id, List.of(second), 1)).isTrue();
            assertThat(reader.findEvents(id, EventFilter.all())).extracting(SessionEvent::getId)
                    .containsExactly(first.getId(), second.getId());
            assertThat(reader.findByMetadata("test", id)).extracting(Session::id).containsExactly(id);

            writer.save(Session.builder().id(otherId).build());
            var duplicate = SessionEvent.builder().id(first.getId()).sessionId(otherId)
                    .message(new UserMessage("重复 ID")).build();
            assertThatThrownBy(() -> writer.appendEvent(duplicate)).isInstanceOf(IllegalStateException.class);
            writer.delete(id);
            assertThat(reader.findById(id)).isNull();
            writer.appendEvent(duplicate);
            assertThat(reader.findEvents(otherId, EventFilter.all())).hasSize(1);
        } finally {
            try {
                writer.delete(id);
                writer.delete(otherId);
            } finally {
                factory.destroy();
            }
        }
    }
}
