package dev.starterkit.integration;

import java.net.URI;

import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** Request JSON or deliver a webhook to one application-configured origin. */
public class PartnerHttpClient {
    private final RestClient http;

    public PartnerHttpClient(RestClient http) {
        this.http = http;
    }

    public <T> T get(String path, Class<T> responseType) {
        return http.get().uri(absolutePath(path)).accept(MediaType.APPLICATION_JSON)
                .retrieve().requiredBody(responseType);
    }

    public void post(String path, Object payload) {
        http.post().uri(absolutePath(path)).contentType(MediaType.APPLICATION_JSON)
                .body(payload).retrieve().toBodilessEntity();
    }

    private static String absolutePath(String path) {
        URI parsed = URI.create(path);
        if (!path.startsWith("/") || path.startsWith("//") || parsed.getRawAuthority() != null
                || parsed.getRawFragment() != null) {
            throw new IllegalArgumentException("Use a path on the configured HTTP origin");
        }
        return path;
    }
}
