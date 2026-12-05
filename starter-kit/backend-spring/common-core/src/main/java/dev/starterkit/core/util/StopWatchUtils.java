package dev.starterkit.core.util;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Purpose: Measure elapsed time with a monotonic clock.
 * Dependencies: JDK.
 * Example: var watch = StopWatchUtils.start(); then use watch.elapsed() after the operation.
 */
public final class StopWatchUtils {
    private final LongSupplier nanoTime;
    private final long started;

    StopWatchUtils(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.started = nanoTime.getAsLong();
    }

    public static StopWatchUtils start() {
        return new StopWatchUtils(System::nanoTime);
    }

    public Duration elapsed() {
        return Duration.ofNanos(nanoTime.getAsLong() - started);
    }
}
