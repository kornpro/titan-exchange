package dev.starterkit;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;

record PostgresTestDatabase(String url, String username, String password, String schema) {
    static PostgresTestDatabase writer() {
        var environment = System.getenv();
        String localUrl = "jdbc:postgresql://127.0.0.1:" + environment.getOrDefault("STARTER_POSTGRES_PORT", "15433")
                + "/starterkit";
        return database(
                environment.getOrDefault("STARTER_TEST_DB_URL", environment.getOrDefault("STARTER_DB_URL", localUrl)),
                environment.getOrDefault("STARTER_TEST_DB_USERNAME",
                        environment.getOrDefault("STARTER_DB_USERNAME", "starterkit")),
                environment.getOrDefault("STARTER_TEST_DB_PASSWORD", environment.get("STARTER_DB_PASSWORD")));
    }

    PostgresTestDatabase reader() {
        var environment = System.getenv();
        return database(environment.getOrDefault("STARTER_TEST_READER_DB_URL", url),
                environment.getOrDefault("STARTER_TEST_READER_DB_USERNAME", username),
                environment.getOrDefault("STARTER_TEST_READER_DB_PASSWORD", password));
    }

    private static PostgresTestDatabase database(String url, String username, String password) {
        if (!url.startsWith("jdbc:postgresql:") || url.contains("currentSchema")) {
            throw new IllegalArgumentException("Provide a PostgreSQL test URL without currentSchema");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("Set STARTER_TEST_DB_PASSWORD or STARTER_DB_PASSWORD for PostgreSQL tests");
        }
        return new PostgresTestDatabase(url, username, password,
                "starter_test_" + UUID.randomUUID().toString().replace("-", ""));
    }

    void registerWriter(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", this::schemaUrl);
        properties.add("spring.datasource.username", this::username);
        properties.add("spring.datasource.password", this::password);
        properties.add("spring.flyway.default-schema", this::schema);
    }

    void registerReader(DynamicPropertyRegistry properties) {
        properties.add("starter.datasource.reader.enabled", () -> true);
        properties.add("starter.datasource.reader.url", this::schemaUrl);
        properties.add("starter.datasource.reader.username", this::username);
        properties.add("starter.datasource.reader.password", this::password);
    }

    JdbcTemplate jdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(schemaUrl(), username, password));
    }

    String schemaUrl() {
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }

    void dropSchema() {
        jdbc().execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }
}
