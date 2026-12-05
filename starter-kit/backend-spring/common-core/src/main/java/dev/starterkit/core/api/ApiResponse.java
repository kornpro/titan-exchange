package dev.starterkit.core.api;

import java.util.List;

public record ApiResponse<T>(boolean success, T data, ApiError error) {
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, null);
    }

    public static ApiResponse<Void> failure(ErrorCode code) {
        return failure(code, List.of());
    }

    public static ApiResponse<Void> failure(ErrorCode code, List<Violation> violations) {
        return new ApiResponse<>(false, null, new ApiError(code.name(), code.message(), List.copyOf(violations)));
    }

    public record ApiError(String code, String message, List<Violation> violations) {}
    public record Violation(String field, String message) {}
}
