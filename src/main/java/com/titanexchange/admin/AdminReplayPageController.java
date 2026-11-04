package com.titanexchange.admin;

import com.titanexchange.replay.OrderReplayService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminReplayPageController {
  private final OrderReplayService replay;

  public AdminReplayPageController(OrderReplayService replay) {
    this.replay = replay;
  }

  @ModelAttribute("adminAccess")
  AdminAccess access(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping("/admin/replay")
  String page(
      @RequestParam(defaultValue = "false") boolean compare,
      @RequestParam(required = false) Long source,
      Model model,
      HttpServletResponse response) {
    model.addAttribute("source", source);
    try {
      model.addAttribute("snapshots", replay.history());
      model.addAttribute("restorations", replay.restorations());
      if (compare) {
        var result = source == null ? replay.compare() : replay.compareArchived(source);
        model.addAttribute("comparison", result);
        model.addAttribute("requestId", UUID.randomUUID());
      }
    } catch (IllegalArgumentException error) {
      response.setStatus(400);
      model.addAttribute("problem", "순번은 0 이상의 정수로 지정해 주세요.");
    } catch (IllegalStateException error) {
      response.setStatus("REPLAY_SNAPSHOT_NOT_FOUND".equals(error.getMessage()) ? 404 : 503);
      model.addAttribute("problem", "비교하지 못했습니다. 선택한 보관본, 기록 손상·누락, 검사 한도 또는 다른 검사 진행 여부를 확인하세요.");
    } catch (org.springframework.dao.DataAccessException error) {
      response.setStatus(503);
      model.addAttribute("problem", "DB 조회에 실패했습니다. 기록이 없거나 비교가 일치한다는 뜻이 아닙니다.");
    }
    return "admin/replay";
  }

  public record RestoreForm(
      UUID requestId, Long sourceSequence, Long expectedSequence, String reason) {}

  @PostMapping("/admin/replay/restore")
  String restore(
      @ModelAttribute RestoreForm form,
      @ModelAttribute("adminAccess") AdminAccess admin,
      Model model,
      HttpServletResponse response) {
    model.addAttribute("form", form);
    if (form.requestId() == null
        || form.sourceSequence() == null
        || form.expectedSequence() == null) {
      response.setStatus(400);
      model.addAttribute("problem", "필수 요청 정보가 없습니다. 비교 화면에서 다시 시작하세요.");
      return "admin/replay-result";
    }
    try {
      model.addAttribute(
          "result",
          replay.restoreSnapshot(
              UUID.fromString(admin.id()),
              form.requestId(),
              form.sourceSequence(),
              form.expectedSequence(),
              form.reason()));
    } catch (IllegalArgumentException error) {
      response.setStatus(400);
      model.addAttribute("problem", "순번과 사유를 확인하고 비교 화면에서 다시 시작하세요. 사유는 1~500자입니다.");
    } catch (IllegalStateException error) {
      String code = error.getMessage();
      if (java.util.Set.of(
              "REPLAY_STATE_CHANGED",
              "REPLAY_NOT_MATCHED",
              "REPLAY_REQUEST_CONFLICT",
              "REPLAY_NOT_INITIALIZED")
          .contains(code)) {
        response.setStatus(409);
        model.addAttribute("problem", "상태가 바뀌었거나 복구 조건이 맞지 않습니다. 다시 비교하고 새 요청으로 진행하세요.");
      } else if ("REPLAY_SNAPSHOT_NOT_FOUND".equals(code)) {
        response.setStatus(404);
        model.addAttribute("problem", "선택한 보관본이 없습니다. 보관본 목록을 확인하세요.");
      } else {
        unavailable(model, response);
      }
    } catch (org.springframework.dao.DataAccessException error) {
      unavailable(model, response);
    }
    return "admin/replay-result";
  }

  private void unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute(
        "problem",
        "처리 결과를 확인하지 못했습니다. 이력과 기록 상태를 확인하세요. 아래 버튼은 같은 요청 번호로 재확인하며, 이미 성공한 작업은 중복 실행하지 않습니다.");
    model.addAttribute("retry", true);
  }
}
