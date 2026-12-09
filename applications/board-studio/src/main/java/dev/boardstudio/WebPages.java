package dev.boardstudio;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
class WebPages {
    @GetMapping({"/login", "/admin", "/boards/{slug}", "/boards/{slug}/posts/{id}"})
    String reactPage() {
        return "forward:/index.html";
    }

    @RestControllerAdvice
    static class ApiErrors {
        @ExceptionHandler(ResponseStatusException.class)
        ResponseEntity<Map<String, String>> status(ResponseStatusException error) {
            return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
        }
    }
}
