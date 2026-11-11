package com.titanexchange.common;

import com.titanexchange.logging.MdcScope;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** 응답 표현을 통일합니다. 상세 메시지에는 비밀값과 외부 오류 원문을 넣지 않습니다. */
public final class ApiProblems {
  private ApiProblems() {}

  public static ProblemDetail create(HttpStatusCode status, String detail) {
    var problem = ProblemDetail.forStatusAndDetail(status, detail);
    var trace = MdcScope.current();
    if (trace != null) {
      problem.setProperty("rootUuid", trace.rootUuid());
      problem.setProperty("uuid", trace.uuid());
    }
    return problem;
  }
}
