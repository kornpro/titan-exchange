package com.titanexchange.logging;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class Slf4jMDCFilterTest {
  @Test
  void ignoresUntrustedUuidAndCleansUpOnFailure() {
    var request = new MockHttpServletRequest();
    var response = new MockHttpServletResponse();
    request.addHeader("X-Header-Token", "attacker-value");
    assertThatIllegalStateException()
        .isThrownBy(
            () ->
                new Slf4jMDCFilter()
                    .doFilter(
                        request,
                        response,
                        (req, res) -> {
                          assertThat(MDC.get("uuid"))
                              .isEqualTo(response.getHeader("X-Header-Token"));
                          assertThat(MDC.get("uuid")).isNotEqualTo("attacker-value");
                          throw new IllegalStateException("test");
                        }));
    assertThat(MDC.get("uuid")).isNull();
    assertThat(MdcScope.current()).isNull();
  }
}
