package dev.starterkit.core.runtime;

import java.io.IOException;

import dev.starterkit.core.util.StopWatchUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestTraceFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(RequestTraceFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var elapsed = StopWatchUtils.start();
        try (var scope = RequestIds.open(request.getHeader(RequestIds.HEADER))) {
            response.setHeader(RequestIds.HEADER, scope.id());
            try {
                chain.doFilter(request, response);
                LOG.info("HTTP method={} status={} elapsedMs={}", request.getMethod(), response.getStatus(),
                        elapsed.elapsed().toMillis());
            } catch (ServletException | IOException | RuntimeException failure) {
                LOG.warn("HTTP method={} failed elapsedMs={}", request.getMethod(), elapsed.elapsed().toMillis());
                throw failure;
            }
        }
    }
}
