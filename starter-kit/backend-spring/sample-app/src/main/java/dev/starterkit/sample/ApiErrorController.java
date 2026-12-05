package dev.starterkit.sample;

import dev.starterkit.core.api.ApiResponse;
import dev.starterkit.core.api.ErrorCode;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Produces the standard API error body for the servlet container's error dispatch. */
@RestController
public class ApiErrorController implements ErrorController {
    @RequestMapping("${spring.web.error.path:${error.path:/error}}")
    public ResponseEntity<ApiResponse<Void>> error(HttpServletRequest request) {
        int status = errorStatus(request);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(ErrorCode.fromHttpStatus(status)));
    }

    private static int errorStatus(HttpServletRequest request) {
        if (request.getDispatcherType() != DispatcherType.ERROR) {
            return HttpStatus.NOT_FOUND.value();
        }
        Object attribute = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (attribute instanceof Integer status && status >= 400 && status < 600) {
            return status;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR.value();
    }
}
