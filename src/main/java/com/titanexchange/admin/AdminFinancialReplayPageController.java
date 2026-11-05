package com.titanexchange.admin;

import com.titanexchange.replay.FinancialReplayService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminFinancialReplayPageController {
  private final FinancialReplayService financial;
  private final com.titanexchange.replay.FinancialArchiveService archives;

  public AdminFinancialReplayPageController(
      FinancialReplayService financial, com.titanexchange.replay.FinancialArchiveService archives) {
    this.financial = financial;
    this.archives = archives;
  }

  @ModelAttribute("adminAccess")
  AdminAccess access(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping("/admin/replay/financial")
  String page(@RequestParam(defaultValue = "false") boolean compare, Model model) {
    model.addAttribute("requestId", UUID.randomUUID());
    try {
      model.addAttribute("history", financial.history());
      model.addAttribute("archives", archives.history());
      model.addAttribute("headSequence", archives.sequence());
      if (compare) model.addAttribute("comparison", financial.compare());
    } catch (RuntimeException error) {
      model.addAttribute("problem", message(error));
    }
    return "admin/financial-replay";
  }

  @PostMapping("/admin/replay/financial/checkpoint")
  String checkpoint(
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    try {
      long sequence = financial.initialize(UUID.fromString(access(request).id()), reason);
      model.addAttribute("notice", "기준 순번 " + sequence + "을 사용합니다. 기존 기준점은 덮어쓰지 않습니다.");
    } catch (RuntimeException error) {
      response.setStatus(409);
      model.addAttribute("problem", message(error));
    }
    return page(false, model);
  }

  @PostMapping("/admin/replay/financial/restore")
  String restore(
      @RequestParam UUID requestId,
      @RequestParam long expectedSequence,
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    try {
      var result =
          financial.restore(
              UUID.fromString(access(request).id()), requestId, expectedSequence, reason);
      model.addAttribute(
          "notice",
          "복구 완료: 잔고 "
              + result.repairedBalances()
              + "건, 재요청 응답 "
              + result.repairedResponses()
              + "건. 재전송이면 이전 결과를 표시합니다.");
    } catch (RuntimeException error) {
      response.setStatus(409);
      model.addAttribute("problem", message(error));
    }
    return page(false, model);
  }

  @PostMapping("/admin/replay/financial/archives/{action}")
  String archive(
      @PathVariable String action,
      @RequestParam UUID requestId,
      @RequestParam(required = false) UUID archiveId,
      @RequestParam long expectedSequence,
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    UUID admin = UUID.fromString(access(request).id());
    try {
      var result =
          switch (action) {
            case "rotate" -> archives.rotate(admin, requestId, expectedSequence, reason);
            case "prune" -> archives.prune(admin, requestId, archiveId, expectedSequence, reason);
            case "recover" ->
                archives.recoverCheckpoint(admin, requestId, archiveId, expectedSequence, reason);
            default -> throw new IllegalArgumentException("FINANCIAL_REQUEST_INVALID");
          };
      model.addAttribute(
          "notice", "보관본 작업 완료. 처리 건수: " + result.affected() + ". 같은 요청 재전송이면 이전 결과입니다.");
    } catch (RuntimeException error) {
      response.setStatus(409);
      model.addAttribute("problem", message(error));
    }
    return page(false, model);
  }

  private String message(RuntimeException error) {
    String code = error.getMessage();
    if ("FINANCIAL_NOT_INITIALIZED".equals(code)) return "기준점이 없습니다. 기존 잔고를 점검한 뒤 기준점을 만드세요.";
    if ("FINANCIAL_ENGINE_RUNNING".equals(code))
      return "거래 엔진이 실행 중입니다. 모든 거래 엔진을 멈춘 정비 환경에서 복구하세요.";
    if ("FINANCIAL_STATE_CHANGED".equals(code)) return "비교 이후 새 거래가 생겼습니다. 다시 비교하세요.";
    if ("FINANCIAL_SOURCE_MISMATCH".equals(code)) return "주문 또는 출금 상태가 기록과 다릅니다. 원인을 먼저 조사하세요.";
    if ("FINANCIAL_REQUEST_INVALID".equals(code)) return "요청 번호, 순번, 사유를 확인하세요.";
    if ("FINANCIAL_ARCHIVE_INVALID".equals(code)) return "보관 파일이 없거나 손상되었습니다. 원본 파일과 보관 경로를 확인하세요.";
    return "기록 손상, 처리 한도 또는 DB 상태를 확인하세요. 요청한 복구는 반영되지 않았습니다.";
  }
}
