package com.titanexchange.config;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.titanexchange.alert.JwksFailureMonitor;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;

class JwksRequestLoggingInterceptorTest {
  @Test
  void httpResultsKeepTheResponseAndDoNotReadSensitiveContent() throws Exception {
    for (HttpStatus status : new HttpStatus[] {HttpStatus.OK, HttpStatus.SERVICE_UNAVAILABLE}) {
      var response = mock(ClientHttpResponse.class);
      when(response.getStatusCode()).thenReturn(status);
      var execution = mock(ClientHttpRequestExecution.class);
      var request = mock(HttpRequest.class);
      byte[] body = "secret-request".getBytes();
      when(execution.execute(request, body)).thenReturn(response);
      Logger logger = (Logger) LoggerFactory.getLogger(JwksRequestLoggingInterceptor.class);
      var events = new ListAppender<ILoggingEvent>();
      events.start();
      logger.addAppender(events);
      var monitor = mock(JwksFailureMonitor.class);
      try {
        assertThat(new JwksRequestLoggingInterceptor(monitor).intercept(request, body, execution))
            .isSameAs(response);
        assertThat(events.list).hasSize(1);
        String message = events.list.getFirst().getFormattedMessage();
        assertThat(message).contains("status=" + status.value()).doesNotContain("secret");
        assertThat(message)
            .contains(
                status.is2xxSuccessful() ? "JWKS_FETCH_HTTP_SUCCEEDED" : "reason=HTTP_STATUS");
        if (status.is2xxSuccessful()) verify(monitor).succeeded();
        else verify(monitor).failed();
        verifyNoMoreInteractions(monitor);
        verifyNoInteractions(request);
        verify(response, never()).getBody();
        verify(response, never()).close();
      } finally {
        logger.detachAppender(events);
        events.stop();
      }
    }
  }

  @Test
  void transportFailurePreservesExceptionWithoutLoggingItsMessageOrStack() throws Exception {
    var failure = new IOException("secret-url-and-token");
    var execution = mock(ClientHttpRequestExecution.class);
    var request = mock(HttpRequest.class);
    byte[] body = new byte[0];
    when(execution.execute(request, body)).thenThrow(failure);
    Logger logger = (Logger) LoggerFactory.getLogger(JwksRequestLoggingInterceptor.class);
    var events = new ListAppender<ILoggingEvent>();
    events.start();
    logger.addAppender(events);
    var monitor = mock(JwksFailureMonitor.class);
    try {
      assertThatThrownBy(
              () -> new JwksRequestLoggingInterceptor(monitor).intercept(request, body, execution))
          .isSameAs(failure);
      assertThat(events.list).hasSize(1);
      var event = events.list.getFirst();
      assertThat(event.getFormattedMessage())
          .contains("reason=TRANSPORT_ERROR")
          .doesNotContain("secret");
      assertThat(event.getThrowableProxy()).isNull();
      verify(monitor).failed();
      verifyNoMoreInteractions(monitor);
    } finally {
      logger.detachAppender(events);
      events.stop();
    }
  }
}
