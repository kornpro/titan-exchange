package com.titanexchange.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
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

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalidArgument(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }
}
