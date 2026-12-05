package dev.starterkit.core.util;

import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;

/**
 * Purpose: Validate objects outside an MVC controller using an existing Bean Validator.
 * Dependencies: Jakarta Validation API and a caller-provided Validator implementation.
 * Example: ValidationUtils.requireValid(validator, command).
 */
public final class ValidationUtils {
    private ValidationUtils() {}

    public static <T> T requireValid(Validator validator, T value) {
        Set<ConstraintViolation<T>> violations = validator.validate(value);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        return value;
    }
}
