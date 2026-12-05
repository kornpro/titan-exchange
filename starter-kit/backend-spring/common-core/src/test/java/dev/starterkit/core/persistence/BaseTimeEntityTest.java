package dev.starterkit.core.persistence;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BaseTimeEntityTest {
    @Test
    void insertInitializesBothTimestampsAndUpdatePreservesCreationTime() {
        var entity = new BaseTimeEntity() {};
        entity.initializeTimestamps();
        var createdAt = entity.getCreatedAt();
        assertNotNull(createdAt);
        assertEquals(createdAt, entity.getUpdatedAt());
        entity.updateTimestamp();
        assertEquals(createdAt, entity.getCreatedAt());
        assertFalse(entity.getUpdatedAt().isBefore(createdAt));
    }
}
