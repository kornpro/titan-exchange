package dev.starterkit.core.util;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Predicate;

/**
 * Purpose: Retry an idempotent operation a limited number of times for selected exceptions.
 * Dependencies: JDK. Callers configure per-attempt timeouts at the operation boundary.
 * Example: RetryUtils.run(3, Duration.ofMillis(50), IOException.class::isInstance, operation).
 */
public final class RetryUtils {
    private RetryUtils() {}

    public static <T> T run(int maxAttempts, Duration delay, Predicate<Exception> retryable, Callable<T> operation)
            throws Exception {
        Objects.requireNonNull(retryable);
        Objects.requireNonNull(operation);
        if (maxAttempts < 1 || delay.isNegative()) {
            throw new IllegalArgumentException("Expected positive attempt count and nonnegative delay");
        }
        try {
            for (int attempt = 1; ; attempt++) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Retry interrupted");
                }
                try {
                    return operation.call();
                } catch (Exception exception) {
                    if (exception instanceof InterruptedException || attempt == maxAttempts
                            || !retryable.test(exception)) {
                        throw exception;
                    }
                    Thread.sleep(delay);
                }
            }
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
            throw interruption;
        }
    }
}
