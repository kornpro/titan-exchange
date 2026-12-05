package dev.starterkit;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ActiveProfiles("local")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiErrorHttpTest {
    private static final String INTERNAL_DETAIL = "internal diagnostic sample";
    private static final PostgresTestDatabase DATABASE = PostgresTestDatabase.writer();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry properties) {
        DATABASE.registerWriter(properties);
    }

    @AfterAll
    static void dropTestSchema() {
        DATABASE.dropSchema();
    }

    @ParameterizedTest
    @CsvSource({
            "400, BAD_REQUEST", "401, UNAUTHORIZED", "403, FORBIDDEN", "404, NOT_FOUND", "409, CONFLICT",
            "413, PAYLOAD_TOO_LARGE", "415, UNSUPPORTED_MEDIA_TYPE", "418, HTTP_ERROR", "503, SERVICE_UNAVAILABLE"
    })
    void containerErrorDispatchKeepsTheOriginalStatusAndReturnsJson(int status, String code) throws Exception {
        assertApiError(get("/__test/error/" + status), status, code);
    }

    @Test
    void unhandledServletExceptionReturns500WithoutInternalDetails() throws Exception {
        assertApiError(get("/__test/error/throw"), 500, "INTERNAL_ERROR");
    }

    @Test
    void directErrorPathAndProtectedApiStillRequireAuthentication() throws Exception {
        assertApiError(get("/error"), 401, "UNAUTHORIZED");
        assertApiError(get("/api/auth/me"), 401, "UNAUTHORIZED");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .header("Accept", "text/html")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertApiError(HttpResponse<String> response, int status, String code) throws Exception {
        assertEquals(status, response.statusCode(), response::body);
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
        assertTrue(response.headers().firstValue("Cache-Control").orElseThrow().contains("no-store"));
        var body = json.readTree(response.body());
        assertTrue(body.path("success").isBoolean());
        assertFalse(body.path("success").booleanValue());
        assertTrue(body.path("data").isNull());
        assertEquals(code, body.path("error").path("code").stringValue());
        assertTrue(body.path("error").path("message").isString());
        assertTrue(body.path("error").path("violations").isArray());
        assertEquals(0, body.path("error").path("violations").size());
        assertFalse(response.body().contains(INTERNAL_DETAIL));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ServletFailures {
        @Bean
        FilterRegistrationBean<Filter> servletFailures() {
            var filter = new FilterRegistrationBean<Filter>((request, response, chain) -> {
                var httpRequest = (HttpServletRequest) request;
                String path = httpRequest.getRequestURI();
                String failure = path.substring(path.lastIndexOf('/') + 1);
                if ("throw".equals(failure)) {
                    throw new ServletException(INTERNAL_DETAIL);
                }
                ((HttpServletResponse) response).sendError(Integer.parseInt(failure), INTERNAL_DETAIL);
            });
            filter.addUrlPatterns("/__test/error/*");
            filter.setDispatcherTypes(DispatcherType.REQUEST);
            filter.setOrder(-200);
            return filter;
        }
    }
}
