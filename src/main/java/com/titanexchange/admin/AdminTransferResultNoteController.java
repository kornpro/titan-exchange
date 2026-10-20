package com.titanexchange.admin;

import com.titanexchange.reconciliation.*;
import jakarta.servlet.http.*;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
@RequestMapping("/admin/reconciliation/transfer-result")
public class AdminTransferResultNoteController {
  private final TransferResultNoteMapper mapper;
  private final TransferResultNoteService service;

  public AdminTransferResultNoteController(
      TransferResultNoteMapper mapper, TransferResultNoteService service) {
    this.mapper = mapper;
    this.service = service;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping
  String detail(
      @RequestParam UUID batchId,
      @RequestParam UUID transferId,
      @RequestParam(defaultValue = "0") long afterId,
      Model model,
      HttpServletResponse response) {
    if (afterId < 0) throw new IllegalArgumentException();
    var issue = mapper.result(batchId.toString(), transferId.toString());
    if (issue == null) return missing(model, response);
    var rows = mapper.history(batchId.toString(), transferId.toString(), afterId);
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("issue", issue);
    model.addAttribute("rows", page);
    model.addAttribute("requestId", UUID.randomUUID());
    model.addAttribute("next", rows.size() > 50 ? page.getLast() : null);
    return "admin/transfer-result-notes";
  }

  @PostMapping("/notes")
  String add(
      @RequestParam UUID batchId,
      @RequestParam UUID transferId,
      @RequestParam UUID requestId,
      @RequestParam String kind,
      @RequestParam String memo,
      @ModelAttribute("adminAccess") AdminAccess access) {
    var note =
        service.add(UUID.fromString(access.id()), requestId, batchId, transferId, kind, memo);
    return "redirect:/admin/reconciliation/transfer-result?batchId="
        + batchId
        + "&transferId="
        + transferId
        + "&afterId="
        + (note.id() - 1);
  }

  @ExceptionHandler(TransferResultNoteService.MissingResult.class)
  String missing(Model model, HttpServletResponse response) {
    response.setStatus(404);
    model.addAttribute("message", "해당 저장된 점검 결과가 없습니다.");
    return "admin/error";
  }

  @ExceptionHandler(TransferResultNoteService.Conflict.class)
  String conflict(Model model, HttpServletResponse response) {
    response.setStatus(409);
    model.addAttribute("message", "같은 요청 ID로 다른 대상이나 내용을 기록할 수 없습니다. 원래 기록을 확인하세요.");
    return "admin/error";
  }

  @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
  String denied(Model model, HttpServletResponse response) {
    response.setStatus(403);
    model.addAttribute("message", "확인·조치 기록 권한이 없습니다.");
    return "admin/error";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  String invalid(Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "대상 UUID, 기록 구분과 1~2000자의 메모, 조회 위치를 확인하세요.");
    return "admin/error";
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  String unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute("message", "기록 조회 또는 저장 여부를 확인하지 못했습니다. 같은 요청 ID로 재시도하거나 이력을 확인하세요.");
    return "admin/error";
  }
}
