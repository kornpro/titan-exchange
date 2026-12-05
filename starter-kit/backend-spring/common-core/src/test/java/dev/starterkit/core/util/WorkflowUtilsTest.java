package dev.starterkit.core.util;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.constraints.NotBlank;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowUtilsTest {
    @Test
    void partitionsInOrderAndDeduplicatesByFirstKey() {
        var input = new ArrayList<>(List.of("A", "b", "a"));
        var chunks = CollectionUtils.partition(input, 2);
        assertEquals(List.of(List.of("A", "b"), List.of("a")), chunks);
        assertEquals(List.of("A", "b"), CollectionUtils.distinctBy(input, value -> value.toLowerCase(Locale.ROOT)));
        input.clear();
        assertEquals(List.of("A", "b"), chunks.getFirst());
        assertThrows(UnsupportedOperationException.class, () -> chunks.getFirst().add("c"));
        assertThrows(IllegalArgumentException.class, () -> CollectionUtils.partition(input, 0));
    }

    @Test
    void mapBuilderKeepsOrderAndRejectsDuplicateKeys() {
        var builder = MapBuilder.<String, Integer>create().put("b", 2).put("a", 1);
        var snapshot = builder.build();
        builder.put("c", 3);
        assertEquals(List.of("b", "a"), List.copyOf(snapshot.keySet()));
        assertThrows(IllegalArgumentException.class, () -> builder.put("a", 4));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("c", 3));
    }

    @Test
    void standaloneValidationReturnsTheObjectOrItsViolations() {
        try (var factory = Validation.byDefaultProvider().configure()
                .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory()) {
            var valid = new RequiredName("Ada");
            assertSame(valid, ValidationUtils.requireValid(factory.getValidator(), valid));
            var failure = assertThrows(ConstraintViolationException.class,
                    () -> ValidationUtils.requireValid(factory.getValidator(), new RequiredName(" ")));
            assertEquals("name", failure.getConstraintViolations().iterator().next().getPropertyPath().toString());
        }
    }

    @Test
    void retryStopsAtSuccessAndDoesNotRetryUnclassifiedExceptions() throws Exception {
        var attempts = new AtomicInteger();
        assertEquals("ok", RetryUtils.run(3, Duration.ZERO, IOException.class::isInstance, () -> {
            if (attempts.incrementAndGet() < 3) {
                throw new IOException();
            }
            return "ok";
        }));
        assertEquals(3, attempts.get());
        assertThrows(IllegalStateException.class, () -> RetryUtils.run(3, Duration.ZERO, IOException.class::isInstance,
                () -> { attempts.incrementAndGet(); throw new IllegalStateException(); }));
        assertEquals(4, attempts.get());
    }

    @Test
    void retryExhaustsTheBudgetAndPreservesInterrupts() {
        var attempts = new AtomicInteger();
        assertThrows(IOException.class, () -> RetryUtils.run(2, Duration.ZERO, IOException.class::isInstance,
                () -> { attempts.incrementAndGet(); throw new IOException(); }));
        assertEquals(2, attempts.get());
        try {
            assertThrows(InterruptedException.class, () -> RetryUtils.run(3, Duration.ZERO, error -> true,
                    () -> { throw new InterruptedException("stop"); }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void stopwatchUsesElapsedMonotonicTime() {
        var clock = new AtomicLong(100);
        var watch = new StopWatchUtils(clock::get);
        assertEquals(Duration.ZERO, watch.elapsed());
        clock.addAndGet(123);
        assertEquals(Duration.ofNanos(123), watch.elapsed());
        assertFalse(StopWatchUtils.start().elapsed().isNegative());
    }

    record RequiredName(@NotBlank String name) {}
}
