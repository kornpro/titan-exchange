package dev.starterkit.core.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ApiResponseTest {
    @Test
    void errorCarriesStableCodeWithoutBusinessExceptionDetails() {
        var exception = new BusinessException(ErrorCode.NOT_FOUND);
        var response = new GlobalExceptionHandler().business(exception);
        assertEquals(404, response.getStatusCode().value());
        assertEquals("NOT_FOUND", response.getBody().error().code());
        assertFalse(response.getBody().success());
        assertNull(response.getBody().data());
        assertEquals("data", ApiResponse.ok("data").data());
    }
}
