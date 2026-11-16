package com.titanexchange.analytics;

import com.titan.analytics.clickhouse.ClickHouseAnalytics;
import com.titan.analytics.ingestion.EventIngestion;
import com.titan.analytics.titan.TitanEvents;
import com.titanexchange.admin.AdminAuthorization;
import com.titanexchange.api.CustomerOrderMapper;
import com.titanexchange.common.JsonSupport;
import com.titanexchange.customer.CustomerWebIdentity;
import com.titanexchange.logging.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
@ConditionalOnProperty(name = "titan.analytics.enabled", havingValue = "true")
public class AnalyticsController {
  public record PageEvent(UUID eventId, Instant occurredAt, String page) {}

  private final ObjectProvider<CustomerWebIdentity> identities;
  private final CustomerOrderMapper customers;
  private final TitanEvents events;
  private final EventIngestion ingestion;
  private final ClickHouseAnalytics store;
  private final AnalyticsOutboxMapper outbox;
  private final String pipeline;

  public AnalyticsController(
      ObjectProvider<CustomerWebIdentity> identities,
      CustomerOrderMapper customers,
      TitanEvents events,
      EventIngestion ingestion,
      ClickHouseAnalytics store,
      AnalyticsOutboxMapper outbox,
      @Value("${titan.analytics.pipeline:titan-analytics-v1}") String pipeline) {
    this.identities = identities;
    this.customers = customers;
    this.events = events;
    this.ingestion = ingestion;
    this.store = store;
    this.outbox = outbox;
    this.pipeline = pipeline;
  }

  @PostMapping("/trade/api/analytics/events")
  @ResponseBody
  @ResponseStatus(HttpStatus.ACCEPTED)
  public void collect(Authentication user, HttpServletRequest request) throws java.io.IOException {
    var identity = identities.getIfAvailable();
    if (identity == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    var jwt = identity.jwt(user, "orders:read");
    String principal = customers.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (principal == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    byte[] body = request.getInputStream().readNBytes(4097);
    if (body.length > 4096) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
    try {
      var input = JsonSupport.mapper().readValue(body, PageEvent.class);
      var trace = MdcScope.current();
      if (trace == null) trace = TraceContext.root();
      var event =
          events.behavior(
              input.eventId(),
              input.occurredAt(),
              principal,
              input.page(),
              UUID.fromString(trace.rootUuid()),
              UUID.fromString(trace.uuid()));
      ingestion.accept(List.of(event));
    } catch (EventIngestion.RateExceeded error) {
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
    } catch (IllegalArgumentException | NullPointerException error) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    } catch (tools.jackson.core.JacksonException error) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    } catch (IllegalStateException error) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }

  @GetMapping("/admin/analytics")
  public String report(
      HttpServletRequest request,
      HttpServletResponse response,
      Model model,
      @RequestParam(defaultValue = "24") int hours) {
    if (hours < 1 || hours > 168) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    model.addAttribute("hours", hours);
    try {
      var rows = new ArrayList<Map>();
      for (String line : store.report(pipeline, hours).split("\n")) {
        if (!line.isBlank()) rows.add(JsonSupport.mapper().readValue(line, Map.class));
      }
      model.addAttribute("rows", rows);
      model.addAttribute("pending", outbox.pendingCount());
    } catch (RuntimeException error) {
      response.setStatus(503);
      model.addAttribute("unavailable", true);
    }
    return "admin/analytics";
  }
}
