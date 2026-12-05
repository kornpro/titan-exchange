package dev.starterkit.core.util;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Purpose: Build immutable maps with insertion order and explicit duplicate rejection.
 * Dependencies: JDK. Builder instances are confined to a single thread.
 * Example: MapBuilder.<String, Integer>create().put("year", 2026).build().
 */
public final class MapBuilder<K, V> {
    private final Map<K, V> entries = new LinkedHashMap<>();

    private MapBuilder() {}

    public static <K, V> MapBuilder<K, V> create() {
        return new MapBuilder<>();
    }

    public MapBuilder<K, V> put(K key, V value) {
        if (entries.putIfAbsent(Objects.requireNonNull(key), Objects.requireNonNull(value)) != null) {
            throw new IllegalArgumentException("Duplicate key");
        }
        return this;
    }

    public Map<K, V> build() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }
}
