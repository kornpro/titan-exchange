package dev.starterkit.core.runtime;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;

/**
 * Purpose: Scope a trace ID to the current request or worker operation.
 * Dependencies: SLF4J with an MDC-capable provider.
 * Example: try (var trace = RequestIds.open(incomingId)) { return trace.id(); }
 */
public final class RequestIds {
    public static final String HEADER = "X-Request-ID";
    public static final String MDC_KEY = "requestId";
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private RequestIds() {}

    public static Optional<String> current() {
        return Optional.ofNullable(MDC.get(MDC_KEY));
    }

    public static Scope open(String candidate) {
        String id = candidate != null && candidate.length() <= 64 && SAFE.matcher(candidate).matches()
                ? candidate : UUID.randomUUID().toString();
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, id);
        return new Scope(id, previous);
    }

    public static final class Scope implements AutoCloseable {
        private final String id;
        private final String previous;

        private Scope(String id, String previous) {
            this.id = id;
            this.previous = previous;
        }

        public String id() {
            return id;
        }

        @Override
        public void close() {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        }
    }
}
