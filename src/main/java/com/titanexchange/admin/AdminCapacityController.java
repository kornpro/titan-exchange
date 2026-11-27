package com.titanexchange.admin;

import com.titanexchange.common.JsonSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** 계산은 저장·설정 변경 없이 수행하고 실제 DB 관측과 사용자의 가정을 구분합니다. */
@Controller
@RequestMapping("/admin/capacity")
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminCapacityController {
  private final CapacityInventory inventory;
  private final JdbcTemplate sql;
  private final JsonMapper json = JsonSupport.mapper();

  public AdminCapacityController(CapacityInventory inventory, JdbcTemplate sql) {
    this.inventory = inventory;
    this.sql = sql;
  }

  @ModelAttribute("adminAccess")
  public AdminAccess access(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute("adminAccess");
  }

  @GetMapping
  public String page(Model model) {
    model.addAttribute("inventory", inventory.read());
    model.addAttribute("references", references());
    return "admin/capacity";
  }

  @GetMapping("/inventory")
  @ResponseBody
  public CapacityInventory.Snapshot inventory() {
    return inventory.read();
  }

  @GetMapping("/references")
  @ResponseBody
  public List<Map<String, Object>> references() {
    // 점검 결과만 읽습니다. 화면 요청으로 전체 업무 테이블을 스캔하지 않습니다.
    return sql.queryForList("""
        SELECT rule_name,status,checked_rows,cycle_errors,last_checked_at,last_completed_at,error_type
        FROM exchange.reference_audit_state ORDER BY rule_name LIMIT 500
        """);
  }

  @PostMapping("/plan")
  @ResponseBody
  public CapacityPlanner.Report plan(@RequestBody CapacityPlanner.Input input) {
    return CapacityPlanner.calculate(input);
  }

  @PostMapping("/calculate")
  public String calculate(@RequestParam String assumptions, Model model) {
    if (assumptions.length() > 8000) throw new IllegalArgumentException("입력은 8,000자 이하입니다.");
    try {
      model.addAttribute(
          "report",
          CapacityPlanner.calculate(json.readValue(assumptions, CapacityPlanner.Input.class)));
    } catch (tools.jackson.core.JacksonException error) {
      throw new IllegalArgumentException("계산 가정 JSON을 확인하세요.");
    }
    model.addAttribute("assumptions", assumptions);
    return page(model);
  }
}
