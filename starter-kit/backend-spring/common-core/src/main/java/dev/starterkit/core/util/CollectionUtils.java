package dev.starterkit.core.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Purpose: Split an input into immutable batches and deduplicate by key in encounter order.
 * Dependencies: JDK.
 * Example: CollectionUtils.partition(rows, 200).
 */
public final class CollectionUtils {
    private CollectionUtils() {}

    public static <T> List<List<T>> partition(List<T> input, int size) {
        if (size < 1) {
            throw new IllegalArgumentException("Partition size must be positive");
        }
        List<List<T>> partitions = new ArrayList<>();
        List<T> batch = new ArrayList<>();
        for (T item : input) {
            batch.add(item);
            if (batch.size() == size) {
                partitions.add(List.copyOf(batch));
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            partitions.add(List.copyOf(batch));
        }
        return List.copyOf(partitions);
    }

    public static <T, K> List<T> distinctBy(Collection<T> input, Function<T, K> key) {
        Set<K> seen = new HashSet<>();
        List<T> distinct = new ArrayList<>();
        for (T item : input) {
            if (seen.add(key.apply(item))) {
                distinct.add(item);
            }
        }
        return List.copyOf(distinct);
    }
}
