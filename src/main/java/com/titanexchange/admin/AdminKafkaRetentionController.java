package com.titanexchange.admin;

import com.titanexchange.kafka.KafkaRetentionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminKafkaRetentionController {
  private final KafkaRetentionService service;

  public AdminKafkaRetentionController(KafkaRetentionService service) {
    this.service = service;
  }

  @GetMapping("/admin/kafka/retention")
  String preview(HttpServletRequest request, HttpServletResponse response, Model model) {
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    try {
      model.addAttribute("preview", service.preview());
    } catch (org.springframework.dao.DataAccessException error) {
      response.setStatus(503);
      model.addAttribute("unavailable", true);
    }
    return "admin/kafka-retention";
  }
}
