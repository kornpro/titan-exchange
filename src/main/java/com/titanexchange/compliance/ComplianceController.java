package com.titanexchange.compliance;

import com.titanexchange.admin.AdminAccess;
import com.titanexchange.common.JsonSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** 관리자 신원은 로그인 세션에서 가져옵니다. 본문으로 관리자 ID를 받지 않습니다. */
@Controller
@RequestMapping("/admin/compliance")
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class ComplianceController {
  private final ComplianceReviewService reviews;
  private final ComplianceGate gate;
  private final JsonMapper json = JsonSupport.mapper();

  public ComplianceController(ComplianceReviewService reviews, ComplianceGate gate) {
    this.reviews = reviews;
    this.gate = gate;
  }

  @ModelAttribute("adminAccess")
  public AdminAccess access(HttpServletRequest r) {
    return (AdminAccess) r.getAttribute("adminAccess");
  }

  private UUID admin(AdminAccess access) {
    return UUID.fromString(access.id());
  }

  @GetMapping
  public String page(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to,
      @RequestParam(required = false) UUID after,
      Model model) {
    if (from == null) from = LocalDate.now(ZoneOffset.UTC).minusDays(7);
    if (to == null) to = LocalDate.now(ZoneOffset.UTC).plusDays(1);
    model.addAttribute(
        "page",
        reviews.list(
            admin(access),
            from.atStartOfDay(ZoneOffset.UTC).toInstant(),
            to.atStartOfDay(ZoneOffset.UTC).toInstant(),
            after));
    model.addAttribute("from", from);
    model.addAttribute("to", to);
    model.addAttribute("enabled", gate.enabled());
    return "admin/compliance";
  }

  @GetMapping("/cases")
  @ResponseBody
  public Object list(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) UUID after) {
    return reviews.list(admin(access), from, to, after);
  }

  @GetMapping("/cases/{id}")
  @ResponseBody
  public Object detail(@RequestAttribute("adminAccess") AdminAccess access, @PathVariable UUID id) {
    return reviews.detail(admin(access), id);
  }

  @GetMapping("/cases/{id}/history")
  @ResponseBody
  public Object history(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestParam(defaultValue = "0") long after) {
    return reviews.history(admin(access), id, after);
  }

  @GetMapping("/review/{id}")
  public String review(
      @RequestAttribute("adminAccess") AdminAccess access, @PathVariable UUID id, Model model) {
    var c = reviews.detail(admin(access), id);
    model.addAttribute("case", c);
    model.addAttribute(
        "example",
        json.writeValueAsString(
            new ComplianceReviewService.Evidence(
                "PERSON",
                "sim-identity",
                null,
                "CLEAR",
                c.kind().equals("IDENTITY") ? null : "sim-counterparty",
                c.kind().equals("IDENTITY") ? "NOT_APPLICABLE" : "MATCH",
                c.kind().equals("IDENTITY") ? null : "sim-transfer",
                c.fingerprint())));
    return "admin/compliance-review";
  }

  public record EvidenceRequest(
      long revision, ComplianceReviewService.Evidence evidence, String reason) {}

  public record DecisionRequest(long revision, boolean approve, int validMinutes, String reason) {}

  @PostMapping("/cases/{id}/evidence")
  @ResponseBody
  public Map<String, String> evidence(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody EvidenceRequest body) {
    reviews.evidence(admin(access), id, body.revision(), body.evidence(), body.reason());
    return Map.of("status", "RECORDED");
  }

  @PostMapping("/cases/{id}/decision")
  @ResponseBody
  public Map<String, String> decision(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody DecisionRequest body) {
    reviews.decide(
        admin(access), id, body.revision(), body.approve(), body.validMinutes(), body.reason());
    return Map.of("status", "RECORDED");
  }

  @PostMapping("/review/{id}/evidence")
  public String evidenceForm(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestParam long revision,
      @RequestParam String evidence,
      @RequestParam String reason) {
    if (evidence.length() > 8000) throw new IllegalArgumentException("모의 증빙은8000자 이하입니다.");
    ComplianceReviewService.Evidence proof;
    try {
      proof = json.readValue(evidence, ComplianceReviewService.Evidence.class);
    } catch (tools.jackson.core.JacksonException e) {
      throw new IllegalArgumentException("증빙 JSON 확인 필요");
    }
    reviews.evidence(admin(access), id, revision, proof, reason);
    return "redirect:/admin/compliance/review/" + id;
  }

  @PostMapping("/review/{id}/decision")
  public String decisionForm(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestParam long revision,
      @RequestParam boolean approve,
      @RequestParam int validMinutes,
      @RequestParam String reason) {
    reviews.decide(admin(access), id, revision, approve, validMinutes, reason);
    return "redirect:/admin/compliance/review/" + id;
  }

  @PostMapping("/subject")
  public String subject(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID actor,
      @RequestParam String action,
      @RequestParam String reason) {
    if (action.equals("BLOCK")) reviews.block(admin(access), actor, reason);
    else if (action.equals("REVERIFY")) reviews.reopen(admin(access), actor, reason);
    else throw new IllegalArgumentException("BLOCK/REVERIFY만 허용합니다.");
    return "redirect:/admin/compliance";
  }
}
