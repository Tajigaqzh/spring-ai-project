package com.hp.springaiproject.config;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;

import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.support.SessionEventCodec;
import org.springframework.ai.session.support.SessionEventCodec.EncodedEvent;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.util.Assert;
import tools.jackson.databind.json.JsonMapper;

public final class RedisSessionRepository implements SessionRepository {

    static final String PREFIX = "spring-ai:{session}:data:";
    private static final String EVENT_OWNERS = "spring-ai:{session}:event-owners";

    // Compare the original snapshot before writing. The event index enforces global ID uniqueness.
    private static final RedisScript<Long> UPDATE = RedisScript.of("""
            local current = redis.call('GET', KEYS[1]) or ''
            if current ~= ARGV[1] then return 0 end
            if ARGV[2] == '' then
                if current ~= '' then
                    for _, event in ipairs(cjson.decode(current).events) do
                        redis.call('HDEL', KEYS[2], event.id)
                    end
                    redis.call('DEL', KEYS[1])
                end
                return 1
            end
            for i = 3, #ARGV do
                local owner = redis.call('HGET', KEYS[2], ARGV[i])
                if owner and owner ~= KEYS[1] then return -1 end
            end
            redis.call('SET', KEYS[1], ARGV[2])
            for i = 3, #ARGV do
                redis.call('HSET', KEYS[2], ARGV[i], KEYS[1])
            end
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json = JsonMapper.builder().build();
    private final SessionEventCodec codec = new SessionEventCodec(json);

    public RedisSessionRepository(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Session save(Session session) {
        return update(key(session.id()), previous -> {
            var stored = StoredSession.from(session, previous);
            return new Change<>(stored, stored.toSession(), List.of());
        });
    }

    @Override
    public boolean saveIfAbsent(Session session) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(session.id()),
                json.writeValueAsString(StoredSession.from(session, null))));
    }

    @Override
    public Session findById(@NonNull String sessionId) {
        var stored = read(key(sessionId));
        return stored == null ? null : stored.toSession();
    }

    @Override
    public List<Session> findByMetadata( String name,  String value) {
        Assert.hasText(name, "name is required");
        Assert.notNull(value, "value is required");
        return keys().stream().map(this::read).filter(Objects::nonNull)
                .map(StoredSession::toSession)
                .filter(s -> s.metadata().containsKey(name) && value.equals(String.valueOf(s.metadata().get(name))))
                .sorted(Comparator.comparing(Session::createdAt).thenComparing(Session::id))
                .toList();
    }

    @Override
    public void delete(@NonNull String sessionId) {
        update(key(sessionId), previous -> new Change<>(null, null, List.of()));
    }

    @Override
    public int deleteExpiredSessions(@NonNull Instant before) {
        Assert.notNull(before, "expiry cut-off is required");
        int deleted = 0;
        for (String key : keys()) {
            if (update(key, previous -> {
                boolean expired = previous != null && previous.expiresAt() != null
                        && Instant.parse(previous.expiresAt()).isBefore(before);
                return new Change<>(expired ? null : previous, expired, List.of());
            })) {
                deleted++;
            }
        }
        return deleted;
    }

    @Override
    public void appendEvent(SessionEvent event) {
        update(key(event.getSessionId()), previous -> {
            requireSession(previous, event.getSessionId());
            if (previous.events().stream().anyMatch(existing -> existing.id().equals(event.getId()))) {
                return new Change<>(previous, null, List.of());
            }
            return append(previous, List.of(event), null);
        });
    }

    @Override
    public boolean appendEvents(@NonNull String sessionId, @NonNull List<SessionEvent> events, long expectedVersion) {
        Assert.notEmpty(events, "events are required");
        return update(key(sessionId), previous -> {
            requireSession(previous, sessionId);
            if (previous.version() != expectedVersion) {
                return new Change<>(previous, false, List.of());
            }
            return append(previous, events, true);
        });
    }

    @Override
    public long getEventVersion(@NonNull String sessionId) {
        var stored = read(key(sessionId));
        return stored == null ? 0 : stored.version();
    }

    @Override
    public List<SessionEvent> findEvents(@NonNull String sessionId, @NonNull EventFilter filter) {
        Assert.notNull(filter, "filter is required");
        var stored = read(key(sessionId));
        if (stored == null) {
            return List.of();
        }
        return filter.apply(stored.events().stream().map(event -> codec
                .decode(new EncodedEvent(EventType.of(event.type()), event.messageType(), event.text(), event.payload()))
                .id(event.id()).sessionId(sessionId).timestamp(Instant.parse(event.timestamp()))
                .metadata(event.metadata()).build()).toList());
    }

    private <T> Change<T> append(StoredSession previous, List<SessionEvent> incoming, T result) {
        var seen = new HashSet<String>();
        previous.events().forEach(event -> seen.add(event.id()));
        var events = new ArrayList<>(previous.events());
        var added = new ArrayList<String>();
        for (var event : incoming) {
            Assert.isTrue(previous.id().equals(event.getSessionId()), "event belongs to another session");
            Assert.isTrue(seen.add(event.getId()), "duplicate event ID: " + event.getId());
            var encoded = codec.encode(event);
            events.add(new StoredEvent(event.getId(), event.getTimestamp().toString(), encoded.type().name(),
                    encoded.messageType(), encoded.text(), encoded.payload(), event.getMetadata()));
            added.add(event.getId());
        }
        return new Change<>(new StoredSession(previous.id(), previous.createdAt(), previous.expiresAt(),
                previous.metadata(), events, previous.version() + 1), result, added);
    }

    private <T> T update(String key, Function<StoredSession, Change<T>> change) {
        for (int attempt = 0; attempt < 32; attempt++) {
            String original = redis.opsForValue().get(key);
            var previous = decode(original);
            var next = change.apply(previous);
            if (next.state() == previous) {
                return next.result();
            }
            var args = new ArrayList<String>();
            args.add(original == null ? "" : original);
            args.add(next.state() == null ? "" : json.writeValueAsString(next.state()));
            args.addAll(next.eventIds());
            Long status = redis.execute(UPDATE, List.of(key, EVENT_OWNERS), args.toArray());
            if (Long.valueOf(1).equals(status)) {
                return next.result();
            }
            if (Long.valueOf(-1).equals(status)) {
                throw new IllegalStateException("Event ID already belongs to another session");
            }
        }
        throw new IllegalStateException("Could not update Redis session after concurrent changes");
    }

    private StoredSession read(String key) {
        return decode(redis.opsForValue().get(key));
    }

    private StoredSession decode(String value) {
        return value == null ? null : json.readValue(value, StoredSession.class);
    }

    private List<String> keys() {
        var keys = new LinkedHashSet<String>();
        try (var cursor = redis.scan(ScanOptions.scanOptions().match(PREFIX + "*").count(100).build())) {
            cursor.forEachRemaining(keys::add);
        }
        return List.copyOf(keys);
    }

    private static String key(String id) {
        Assert.hasText(id, "session ID is required");
        return PREFIX + id;
    }

    private static void requireSession(StoredSession session, String id) {
        Assert.notNull(session, "Session not found: " + id);
    }

    private record Change<T>(StoredSession state, T result, List<String> eventIds) {}

    private record StoredEvent(String id, String timestamp, String type, MessageType messageType,
                               String text, String payload, Map<String, Object> metadata) {}

    private record StoredSession(String id, String createdAt, String expiresAt, Map<String, Object> metadata,
                                 List<StoredEvent> events, long version) {
        static StoredSession from(Session session, StoredSession previous) {
            return new StoredSession(session.id(), previous == null ? session.createdAt().toString() : previous.createdAt(),
                    session.expiresAt() == null ? null : session.expiresAt().toString(), session.metadata(),
                    previous == null ? List.of() : previous.events(), previous == null ? 0 : previous.version());
        }

        Session toSession() {
            return Session.builder().id(id).createdAt(Instant.parse(createdAt))
                    .expiresAt(expiresAt == null ? null : Instant.parse(expiresAt)).metadata(metadata).build();
        }
    }
}
