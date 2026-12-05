package dev.starterkit.integration;

import java.io.IOException;

import dev.starterkit.core.runtime.RequestIds;
import dev.starterkit.core.util.StopWatchUtils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

final class PartnerRequestTrace implements ClientHttpRequestInterceptor {
    private static final Logger LOG = LoggerFactory.getLogger(PartnerRequestTrace.class);

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        RequestIds.current().ifPresent(id -> request.getHeaders().set(RequestIds.HEADER, id));
        var watch = StopWatchUtils.start();
        ClientHttpResponse response = null;
        try {
            response = execution.execute(request, body);
            LOG.info("Partner HTTP host={} method={} status={} elapsedMs={}", request.getURI().getHost(),
                    request.getMethod(), response.getStatusCode().value(), watch.elapsed().toMillis());
            return response;
        } catch (IOException | RuntimeException failure) {
            if (response != null) {
                response.close();
            }
            LOG.warn("Partner HTTP host={} method={} failed elapsedMs={}", request.getURI().getHost(),
                    request.getMethod(), watch.elapsed().toMillis());
            throw failure;
        }
    }
}
