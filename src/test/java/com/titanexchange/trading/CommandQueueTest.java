package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CommandQueueTest {
  @ParameterizedTest
  @ValueSource(strings = {"array", "disruptor"})
  void preservesOrderAcrossWrapsAndRejectsFullQueue(String type) throws Exception {
    CommandQueue<Integer> queue = CommandQueue.create(type, 2);
    for (int i = 0; i < 100; i++) {
      assertThat(queue.offer(i)).isTrue();
      assertThat(queue.offer(i + 1)).isTrue();
      assertThat(queue.offer(-1)).isFalse();
      assertThat(queue.size()).isEqualTo(2);
      assertThat(queue.poll()).isEqualTo(i);
      assertThat(queue.poll()).isEqualTo(i + 1);
      assertThat(queue.poll()).isNull();
    }
    assertThat(queue.poll(2, TimeUnit.MILLISECONDS)).isNull();
    Thread.currentThread().interrupt();
    assertThatThrownBy(() -> queue.poll(1, TimeUnit.SECONDS))
        .isInstanceOf(InterruptedException.class);
    assertThat(Thread.interrupted()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"array", "disruptor"})
  void concurrentProducersLoseNothingAndKeepEachProducersOrder(String type) throws Exception {
    CommandQueue<Integer> queue = CommandQueue.create(type, 16);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    try (var workers = Executors.newFixedThreadPool(4)) {
      List<Future<?>> tasks = new ArrayList<>();
      for (int p = 0; p < 4; p++) {
        int producer = p;
        tasks.add(
            workers.submit(
                () -> {
                  for (int i = 0; i < 200; i++) {
                    while (!queue.offer(producer * 200 + i)) {
                      if (System.nanoTime() > deadline)
                        throw new IllegalStateException("producer timeout");
                      Thread.yield();
                    }
                  }
                }));
      }
      int[] next = new int[4];
      for (int count = 0; count < 800; count++) {
        Integer value = queue.poll(1, TimeUnit.SECONDS);
        assertThat(value).isNotNull();
        int producer = value / 200;
        assertThat(value % 200).isEqualTo(next[producer]++);
      }
      for (var task : tasks) task.get(1, TimeUnit.SECONDS);
      assertThat(queue.size()).isZero();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"array", "disruptor"})
  void publicationWakesSleepingConsumerAndInterruptAllowsReuse(String type) throws Exception {
    CommandQueue<Integer> queue = CommandQueue.create(type, 2);
    var result = new CompletableFuture<Integer>();
    Thread consumer =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    result.complete(queue.poll(30, TimeUnit.SECONDS));
                  } catch (InterruptedException error) {
                    result.completeExceptionally(error);
                  }
                });
    try {
      awaitWaiting(consumer);
      assertThat(queue.offer(7)).isTrue();
      assertThat(result.get(2, TimeUnit.SECONDS)).isEqualTo(7);
    } finally {
      consumer.interrupt();
      consumer.join(2000);
    }

    var interrupted = new CompletableFuture<Boolean>();
    Thread nextConsumer =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    queue.poll(30, TimeUnit.SECONDS);
                    interrupted.complete(false);
                  } catch (InterruptedException expected) {
                    interrupted.complete(true);
                  }
                });
    try {
      awaitWaiting(nextConsumer);
      nextConsumer.interrupt();
      assertThat(interrupted.get(2, TimeUnit.SECONDS)).isTrue();
    } finally {
      nextConsumer.interrupt();
      nextConsumer.join(2000);
    }
    assertThat(queue.offer(8)).isTrue();
    assertThat(queue.poll()).isEqualTo(8);
  }

  private static void awaitWaiting(Thread thread) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (thread.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
      Thread.sleep(1);
    }
    assertThat(thread.getState()).isEqualTo(Thread.State.TIMED_WAITING);
  }

  @Test
  void invalidConfigurationFailsBeforeStartingEngine() {
    assertThatThrownBy(() -> CommandQueue.create("disruptor", 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CommandQueue.create("typo", 1024))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
