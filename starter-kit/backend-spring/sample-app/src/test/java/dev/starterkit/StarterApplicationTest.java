package dev.starterkit;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import dev.starterkit.core.page.PageRequestDto;
import dev.starterkit.core.runtime.RequestIds;
import dev.starterkit.core.runtime.RequestTraceFilter;
import dev.starterkit.jpa.ProcessedEventStore;
import dev.starterkit.integration.PartnerHttpClient;
import dev.starterkit.integration.RedisCache;
import dev.starterkit.sample.note.WorkNote;
import dev.starterkit.sample.note.WorkNoteDao;
import dev.starterkit.sample.project.Project;
import dev.starterkit.sample.project.ProjectRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("local")
@SpringBootTest(properties = {
        "STARTER_LOCAL_USERNAME=phase1-test",
        "STARTER_LOCAL_PASSWORD=unit-test-password",
        "STARTER_CORS_ORIGINS=http://localhost:5173"
})
class StarterApplicationTest {
    private static final PostgresTestDatabase DATABASE = PostgresTestDatabase.writer();

    @TempDir static Path uploadDirectory;

    @Autowired WebApplicationContext web;
    @Autowired ApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkNoteDao notes;
    @Autowired ProcessedEventStore events;
    @Autowired RequestTraceFilter requestTraceFilter;
    @Autowired ProjectRepository projects;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    MockMvc mvc;

    @DynamicPropertySource
    static void resources(DynamicPropertyRegistry properties) {
        properties.add("starter.uploads.directory", () -> uploadDirectory.toString());
        DATABASE.registerWriter(properties);
    }

    @AfterAll
    static void dropTestSchema() {
        DATABASE.dropSchema();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(requestTraceFilter).apply(springSecurity()).build();
        jdbc.update("DELETE FROM work_notes");
        jdbc.update("DELETE FROM projects");
        jdbc.update("DELETE FROM processed_events");
    }

    @Test
    void authenticatesThroughRealCsrfAndSessionFlow() throws Exception {
        mvc.perform(get("/api/auth/me").header(RequestIds.HEADER, "test-trace"))
                .andExpect(status().isUnauthorized()).andExpect(header().string(RequestIds.HEADER, "test-trace"))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mvc.perform(post("/api/auth/login")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", "phase1-test").param("password", "bad"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        MvcResult before = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        var beforeSession = (MockHttpSession) before.getRequest().getSession(false);
        String anonymousId = beforeSession.getId();
        MvcResult login = mvc.perform(post("/api/auth/login").session(beforeSession)
                        .header("X-CSRF-TOKEN", token(before))
                        .param("username", "phase1-test").param("password", "unit-test-password"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value("phase1-test")).andReturn();
        var authenticated = (MockHttpSession) login.getRequest().getSession(false);
        assertNotEquals(anonymousId, authenticated.getId());
        mvc.perform(get("/api/auth/me").session(authenticated)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authorities").value(hasItem("ROLE_USER")));
        mvc.perform(get("/api/admin/example").session(authenticated)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mvc.perform(post("/api/auth/logout").session(authenticated).header("X-CSRF-TOKEN", token(before)))
                .andExpect(status().isForbidden());
        MvcResult after = mvc.perform(get("/api/auth/csrf").session(authenticated)).andReturn();
        mvc.perform(post("/api/auth/logout").session(authenticated).header("X-CSRF-TOKEN", token(after)))
                .andExpect(status().isOk());
        assertTrue(authenticated.isInvalid());
    }

    @Test
    void corsApprovesTheConfiguredOriginAndRejectsOthers() throws Exception {
        mvc.perform(options("/api/auth/login").header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "X-CSRF-TOKEN"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
        mvc.perform(options("/api/auth/login").header("Origin", "https://other.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    void validationAndMvcErrorsHaveStableResponses() throws Exception {
        mvc.perform(post("/api/projects").with(user("editor")).with(csrf())
                        .contentType("application/json").content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.violations[0].field").value("name"));
        mvc.perform(get("/api/work-notes").with(user("editor")).param("size", "101"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));
        mvc.perform(get("/api/projects/not-a-number").with(user("editor")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));
        mvc.perform(get("/api/projects/99999999").with(user("editor")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void jpaCreatesTimestampsAndPagesByStableOrderOrCursor() throws Exception {
        String payload = "{\"name\":\"Catalog\"}";
        MvcResult first = mvc.perform(post("/api/projects").with(user("editor")).with(csrf())
                        .contentType("application/json").content(payload))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.createdAt").exists())
                .andExpect(jsonPath("$.data.updatedAt").exists()).andReturn();
        long firstId = json.readTree(first.getResponse().getContentAsString()).path("data").path("id").longValue();
        long lastId = projects.save(new Project("Second")).getId();
        mvc.perform(get("/api/projects").with(user("editor")).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(firstId))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get("/api/projects/scroll").with(user("editor")).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.nextCursor").value(firstId));
        mvc.perform(get("/api/projects/scroll").with(user("editor")).param("size", "1")
                        .param("after", Long.toString(firstId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(lastId))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    @Test
    void mybatisCrudSearchAndChunkedBatchWorkTogether() throws Exception {
        UUID id = UUID.randomUUID();
        assertTrue(notes.findById(id).isEmpty());
        assertEquals(1, notes.insert(new WorkNote(id, "Initial", "OPEN")));
        assertEquals(List.of(new WorkNote(id, "Initial", "OPEN")), notes.findAll());
        assertEquals(1, notes.update(new WorkNote(id, "Edited", "DONE")));
        assertEquals("Edited", notes.findById(id).orElseThrow().title());
        assertEquals(1, notes.findPage(new PageRequestDto(0, 1)).totalElements());
        assertTrue(notes.findPage(new PageRequestDto(1, 1)).items().isEmpty());
        assertEquals(1, notes.deleteById(id));
        assertEquals(0, notes.count());

        assertEquals(101, notes.insertBatch(batch(101)));
        assertEquals(101, notes.count());
        mvc.perform(get("/api/work-notes/search").with(user("editor")).param("status", "OPEN").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("OPEN"));
        mvc.perform(get("/api/work-notes/search").with(user("editor")).param("status", "DONE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void laterBatchFailureRollsBackEarlierMyBatisChunksAndJpaWrites() {
        var batch = new ArrayList<>(batch(100));
        batch.add(batch.getFirst());
        assertThrows(DataIntegrityViolationException.class, () -> new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {
                    projects.saveAndFlush(new Project("Roll back"));
                    notes.insertBatch(batch);
                }));
        assertEquals(0, notes.count());
        assertEquals(0, projects.count());
    }

    @Test
    void storesRawUploadsAndOnlyIntendedThumbnailOutput() throws Exception {
        var raw = new MockMultipartFile("file", "draft.txt", "text/plain", new byte[]{1, 2, 3});
        MvcResult uploaded = mvc.perform(multipart("/api/uploads").file(raw).with(user("editor")).with(csrf()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.bytes").value(3)).andReturn();
        String id = json.readTree(uploaded.getResponse().getContentAsString()).path("data").path("id").stringValue();
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(uploadDirectory.resolve(id)));

        var encoded = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(640, 320, BufferedImage.TYPE_INT_RGB), "png", encoded);
        var image = new MockMultipartFile("file", "image.png", "image/png", encoded.toByteArray());
        mvc.perform(multipart("/api/uploads/thumbnail").file(image).with(user("editor")).with(csrf()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.metadata.width").value(512))
                .andExpect(jsonPath("$.data.metadata.height").value(256));
        mvc.perform(multipart("/api/uploads/thumbnail").file(raw).with(user("editor")).with(csrf()))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.error.code").value("UNSUPPORTED_MEDIA_TYPE"));
        try (var uploads = Files.list(uploadDirectory)) {
            assertEquals(2, uploads.count());
        }
    }

    @Test
    void retriedEventClaimsRollBackWithBusinessWorkAndCompetingClaimsSucceedOnlyOnce() throws Exception {
        var transaction = new TransactionTemplate(transactions);
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            assertTrue(events.claim("billing", "order-42"));
            projects.save(new Project("rolled back"));
            throw new IllegalStateException("Delivery will be retried");
        }));
        assertEquals(0, projects.count());

        var ready = new CountDownLatch(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var process = (java.util.concurrent.Callable<Boolean>) () -> {
                ready.countDown();
                if (!ready.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Both consumers must be ready");
                }
                return transaction.execute(status -> {
                    boolean claimed = events.claim("billing", "order-42");
                    if (claimed) {
                        projects.save(new Project("processed"));
                    }
                    return claimed;
                });
            };
            var first = workers.submit(process);
            var second = workers.submit(process);
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, projects.count());
    }

    @Test
    void optionalAdaptersAreOffByDefault() {
        assertTrue(context.getBeansOfType(RedisCache.class).isEmpty());
        assertTrue(context.getBeansOfType(PartnerHttpClient.class).isEmpty());
    }

    private String token(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).path("data").path("token").stringValue();
    }

    private static List<WorkNote> batch(int size) {
        List<WorkNote> batch = new ArrayList<>();
        for (int index = 0; index < size; index++) {
            batch.add(new WorkNote(UUID.randomUUID(), "Note " + index, "OPEN"));
        }
        return batch;
    }
}
