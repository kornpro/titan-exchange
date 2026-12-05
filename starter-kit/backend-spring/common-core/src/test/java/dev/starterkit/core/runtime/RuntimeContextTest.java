package dev.starterkit.core.runtime;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeContextTest {
    @Test
    void invalidIdsAreReplacedAndNestedScopesRestoreTheParent() {
        try (var first = RequestIds.open("external-42")) {
            assertEquals("external-42", RequestIds.current().orElseThrow());
            try (var inner = RequestIds.open("invalid header with spaces")) {
                assertEquals(inner.id(), UUID.fromString(inner.id()).toString());
            }
            assertEquals(first.id(), RequestIds.current().orElseThrow());
        }
        assertTrue(RequestIds.current().isEmpty());
    }

    @Test
    void workerCopiesTraceContextAndRejectsWorkWhenQueueIsFull() throws Exception {
        var executor = new BoundedWorkConfiguration().starterWorkExecutor(1, 1);
        executor.initialize();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            try (var scope = RequestIds.open("job-42")) {
                var busy = executor.submit(() -> {
                    started.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Worker was not released");
                    }
                    return RequestIds.current().orElseThrow();
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var queued = executor.submit(() -> RequestIds.current().orElseThrow());
                assertThrows(TaskRejectedException.class, () -> executor.execute(() -> {}));
                release.countDown();
                assertEquals("job-42", busy.get(5, TimeUnit.SECONDS));
                assertEquals("job-42", queued.get(5, TimeUnit.SECONDS));
            }
            assertTrue(executor.submit(RequestIds::current).get(5, TimeUnit.SECONDS).isEmpty());
        } finally {
            release.countDown();
            executor.shutdown();
        }
    }
}
