package dev.starterkit;

import java.util.List;
import java.util.UUID;

import dev.starterkit.sample.note.WorkNote;
import dev.starterkit.sample.note.WorkNoteDao;
import dev.starterkit.sample.project.Project;
import dev.starterkit.sample.project.ProjectRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@ActiveProfiles("local")
@SpringBootTest
class ReadRoutingTest {
    private static final PostgresTestDatabase WRITER = PostgresTestDatabase.writer();
    private static final PostgresTestDatabase READER = WRITER.reader();

    @Autowired ProjectRepository projects;
    @Autowired WorkNoteDao notes;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;

    @DynamicPropertySource
    static void dataSources(DynamicPropertyRegistry registry) {
        WRITER.registerWriter(registry);
        READER.registerReader(registry);
    }

    @AfterAll
    static void removeTestSchemas() {
        try {
            READER.dropSchema();
        } finally {
            WRITER.dropSchema();
        }
    }

    @Test
    void realJpaAndMyBatisReadsUseReaderWhileWritesAndFlywayUseWriter() {
        assertEquals(WRITER.schema(), jdbc.queryForObject("SELECT current_schema()", String.class));
        assertNull(READER.jdbc().queryForObject("SELECT to_regclass(?)::text", String.class,
                READER.schema() + ".flyway_schema_history"));
        Flyway.configure().dataSource(READER.schemaUrl(), READER.username(), READER.password())
                .defaultSchema(READER.schema()).load().migrate();

        projects.save(new Project("writer project"));
        notes.insert(new WorkNote(UUID.randomUUID(), "writer note", "OPEN"));
        READER.jdbc().update("INSERT INTO projects(name, created_at, updated_at) VALUES (?, now(), now())",
                "reader project");
        READER.jdbc().update("INSERT INTO work_notes(id, title, status) VALUES (?, ?, ?)",
                UUID.randomUUID(), "reader note", "OPEN");

        assertEquals(List.of("reader project"), projects.findAll().stream().map(Project::getName).toList());
        assertEquals(List.of("reader note"), notes.findAll().stream().map(WorkNote::title).toList());

        new TransactionTemplate(manager).executeWithoutResult(status -> {
            assertEquals(WRITER.schema(), jdbc.queryForObject("SELECT current_schema()", String.class));
            assertEquals(List.of("writer project"), projects.findAll().stream().map(Project::getName).toList());
            assertEquals(List.of("writer note"), notes.findAll().stream().map(WorkNote::title).toList());
        });

        TransactionTemplate readOnly = new TransactionTemplate(manager);
        readOnly.setReadOnly(true);
        readOnly.executeWithoutResult(status -> {
            assertEquals(READER.schema(), jdbc.queryForObject("SELECT current_schema()", String.class));
            assertThrows(IllegalTransactionStateException.class,
                    () -> notes.insert(new WorkNote(UUID.randomUUID(), "refuse write", "OPEN")));
        });
        assertThrows(DataAccessException.class, () -> readOnly.executeWithoutResult(status ->
                jdbc.update("UPDATE work_notes SET title = 'refuse JDBC write'")));
    }
}
