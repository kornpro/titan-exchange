package com.titanexchange.admin;

import com.titanexchange.kafka.KafkaConsumerProgress;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminKafkaController {
  private final AdminKafkaService service;
  private final KafkaConsumerProgress consumerProgress;
  private final boolean enabled;
  private final boolean workerEnabled;
  private final boolean redisEnabled;

  public AdminKafkaController(
      AdminKafkaService service,
      KafkaConsumerProgress consumerProgress,
      @Value("${titan.kafka.enabled:false}") boolean enabled,
      @Value("${titan.kafka.worker-enabled:true}") boolean workerEnabled,
      @Value("${titan.market.redis-enabled:false}") boolean redisEnabled) {
    this.service = service;
    this.consumerProgress = consumerProgress;
    this.enabled = enabled;
    this.workerEnabled = workerEnabled;
    this.redisEnabled = redisEnabled;
  }

  @GetMapping("/admin/kafka")
  String status(HttpServletRequest request, HttpServletResponse response, Model model) {
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    model.addAttribute("kafkaEnabled", enabled);
    model.addAttribute("workerEnabled", enabled && workerEnabled);
    model.addAttribute("redisEnabled", redisEnabled);
    try {
      model.addAttribute("report", service.read());
    } catch (org.springframework.dao.DataAccessException | IllegalStateException error) {
      response.setStatus(503);
      model.addAttribute("unavailable", true);
    }
    model.addAttribute("consumerProgress", consumerProgress.read());
    return "admin/kafka";
  }
}
