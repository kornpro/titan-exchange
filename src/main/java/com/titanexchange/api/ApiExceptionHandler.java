package com.titanexchange.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
  @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
  ProblemDetail responseStatus(org.springframework.web.server.ResponseStatusException error) {
    return ProblemDetail.forStatusAndDetail(
        error.getStatusCode(), error.getReason() == null ? "요청 상태를 확인하세요." : error.getReason());
  }

  @ExceptionHandler(OrderApiException.class)
  ProblemDetail orderError(OrderApiException error) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(error.status, error.code);
    problem.setProperty("code", error.code);
    problem.setProperty("requestId", error.requestId);
    var trace = com.titanexchange.logging.MdcScope.current();
    if (trace != null) {
      problem.setProperty("rootUuid", trace.rootUuid());
      problem.setProperty("uuid", trace.uuid());
    }
    return problem;
  }

  @ExceptionHandler({
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.http.converter.HttpMessageNotReadableException.class
  })
  ProblemDetail invalidRequest(Exception error) {
    // 컨테이너 오류 페이지로 보내지 않고 잘못된 입력을 400으로 직접 반환합니다.
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "필수 항목과 입력 형식을 확인하세요.");
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalidArgument(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }
}
