package com.titanexchange.admin;

import com.titanexchange.logging.MdcScope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@RequestMapping("/admin/outbox")
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminOutboxController {
  private final AdminOutboxMapper mapper;
  private final AdminOutboxService service;

  public AdminOutboxController(AdminOutboxMapper mapper, AdminOutboxService service) {
    this.mapper = mapper;
    this.service = service;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping
  String failed(
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) Instant afterTime,
      @RequestParam(required = false) UUID afterId,
      Model model) {
    if (to == null) to = Instant.now().truncatedTo(ChronoUnit.MICROS);
    if (from == null) from = to.minus(Duration.ofDays(1));
    var rows = mapper.failed(new AdminOutboxSearch(from, to, afterTime, afterId));
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("rows", page);
    model.addAttribute("from", from);
    model.addAttribute("to", to);
    if (rows.size() > 50) model.addAttribute("next", page.getLast());
    return "admin/outbox-list";
  }

  @GetMapping("/detail")
  String detail(
      @RequestParam UUID id,
      @RequestParam(defaultValue = "0") int after,
      Model model,
      HttpServletResponse response) {
    if (after < 0) throw new IllegalArgumentException("시도 번호는 0 이상입니다.");
    var job = mapper.find(id);
    if (job == null) {
      response.setStatus(404);
      model.addAttribute("message", "알림을 찾을 수 없습니다.");
      return "admin/error";
    }
    var attempts = mapper.attempts(id, after);
    var page = attempts.subList(0, Math.min(50, attempts.size()));
    model.addAttribute("job", job);
    model.addAttribute("attempts", page);
    model.addAttribute("requestId", UUID.randomUUID().toString());
    if (attempts.size() > 50) model.addAttribute("next", page.getLast().number());
    return "admin/outbox-detail";
  }

  @PostMapping("/{id}/retry")
  String retry(
      @PathVariable UUID id,
      @RequestParam String requestId,
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    model.addAttribute("requestId", requestId);
    var trace = MdcScope.current();
    if (trace != null) model.addAttribute("attemptRoot", trace.rootUuid());
    try {
      var result =
          service.retry(
              UUID.fromString(admin(request).id()), id, requestId, reason, request.getRemoteAddr());
      model.addAttribute("result", result);
      response.setStatus(
          switch (result.code()) {
            case "RETRY_SCHEDULED" -> 200;
            case "OUTBOX_NOT_FOUND" -> 404;
            default -> 409;
          });
    } catch (AdminOutboxService.Conflict error) {
      response.setStatus(409);
      model.addAttribute("message", "같은 요청 ID의 대상 또는 사유가 다릅니다. 기존 결과를 확인하세요.");
    } catch (AccessDeniedException error) {
      response.setStatus(403);
      model.addAttribute("message", "재시도 권한이 없습니다.");
    } catch (IllegalArgumentException error) {
      throw error;
    } catch (RuntimeException error) {
      response.setStatus(503);
      model.addAttribute("message", "재예약 결과를 확인하지 못했습니다. 같은 요청 ID로 결과를 조회하세요.");
    }
    return "admin/outbox-result";
  }

  @GetMapping("/result")
  String result(
      @RequestParam String requestId,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    if (requestId.isBlank() || requestId.length() > 128) throw new IllegalArgumentException();
    model.addAttribute("requestId", requestId);
    var result = mapper.result(UUID.fromString(admin(request).id()), requestId);
    if (result == null) {
      response.setStatus(404);
      model.addAttribute("message", "확정 결과가 없습니다. 아직 처리 중일 수도 있습니다.");
    } else model.addAttribute("result", result);
    return "admin/outbox-result";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalid(Exception error, HttpServletResponse response, Model model) {
    response.setStatus(400);
    model.addAttribute("message", "UUID, 최대 31일 기간, 요청 ID(1~128자), 사유(1~1000자)를 확인하세요.");
    return "admin/error";
  }
}
