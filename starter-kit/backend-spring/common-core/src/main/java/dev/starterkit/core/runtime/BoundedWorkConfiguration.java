package dev.starterkit.core.runtime;

import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
public class BoundedWorkConfiguration {
    @Bean(name = "starterWorkExecutor", defaultCandidate = false)
    ThreadPoolTaskExecutor starterWorkExecutor(@Value("${starter.work.workers:4}") int workers,
            @Value("${starter.work.queue-capacity:100}") int queueCapacity) {
        if (workers < 1 || queueCapacity < 0) {
            throw new IllegalArgumentException("Expected positive workers and nonnegative queue capacity");
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(workers);
        executor.setMaxPoolSize(workers);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("starter-work-");
        executor.setTaskDecorator(task -> {
            Map<String, String> captured = MDC.getCopyOfContextMap();
            return () -> runWithContext(captured, task);
        });
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }

    private static void runWithContext(Map<String, String> captured, Runnable task) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        try {
            setContext(captured);
            task.run();
        } finally {
            setContext(previous);
        }
    }

    private static void setContext(Map<String, String> values) {
        if (values == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(values);
        }
    }
}
