package com.titanexchange.withdrawalsecurity;

import com.titanexchange.api.CustomerOrderMapper;
import com.titanexchange.customer.CustomerWebIdentity;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** 로그인 세션과 CSRF로 주소를 관리합니다. API 키로 OTP를 설정하는 우회 경로는 없습니다. */
@Controller
@RequestMapping("/trade/security")
@ConditionalOnProperty(name = "titan.customer-web.enabled", havingValue = "true")
public class WithdrawalSecurityController {
  private final CustomerWebIdentity identity;
  private final CustomerOrderMapper customers;
  private final CustomerOtpService otp;
  private final WithdrawalAddressService addresses;

  public WithdrawalSecurityController(
      CustomerWebIdentity identity,
      CustomerOrderMapper customers,
      CustomerOtpService otp,
      WithdrawalAddressService addresses) {
    this.identity = identity;
    this.customers = customers;
    this.otp = otp;
    this.addresses = addresses;
  }

  @ModelAttribute
  void headers(HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("Referrer-Policy", "no-referrer");
  }

  private UUID actor(Authentication user) {
    var jwt = identity.jwt(user, "withdrawals:write");
    String actor = customers.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (actor == null)
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "CUSTOMER_NOT_REGISTERED");
    return UUID.fromString(actor);
  }

  @GetMapping
  public String page(
      Authentication user,
      Model model,
      @RequestParam(defaultValue = "9223372036854775807") long before) {
    model.addAttribute("enabled", addresses.enabled());
    if (addresses.enabled()) {
      UUID actor = actor(user);
      model.addAttribute("confirmed", addresses.confirmed(actor));
      model.addAttribute("addresses", addresses.list(actor));
      model.addAttribute("events", addresses.events(actor, before));
      model.addAttribute("now", Instant.now());
    }
    return "customer/withdrawal-security";
  }

  @PostMapping("/otp/setup")
  public String setup(Authentication user, Model model) {
    UUID actor = actor(user);
    // 최초 기기 등록에는 오래된 로그인 세션을 사용하지 않습니다.
    if (!(user.getPrincipal() instanceof OidcUser oidc)) {
      org.slf4j.LoggerFactory.getLogger(getClass())
          .info("OTP_SETUP_REAUTH_REQUIRED reason=OIDC_PRINCIPAL_MISSING");
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "FRESH_LOGIN_REQUIRED");
    }
    Instant authenticated = oidc.getIdToken().getClaimAsInstant("auth_time");
    Instant now = Instant.now();
    if (authenticated == null
        || authenticated.isBefore(now.minusSeconds(300))
        || authenticated.isAfter(now.plusSeconds(5))) {
      org.slf4j.LoggerFactory.getLogger(getClass())
          .info(
              "OTP_SETUP_REAUTH_REQUIRED auth_time_present={} age_seconds={}",
              authenticated != null,
              authenticated == null
                  ? null
                  : java.time.Duration.between(authenticated, now).getSeconds());
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "FRESH_LOGIN_REQUIRED");
    }
    model.addAttribute("enrollment", otp.begin(actor));
    return "customer/otp-setup";
  }

  @PostMapping("/otp/confirm")
  public String confirm(Authentication user, @RequestParam String code) {
    otp.verify(actor(user), code, true);
    return "redirect:/trade/security";
  }

  @PostMapping("/addresses")
  public String add(
      Authentication user,
      @RequestParam String asset,
      @RequestParam String network,
      @RequestParam String address,
      @RequestParam(defaultValue = "") String memo,
      @RequestParam String label,
      @RequestParam String code) {
    addresses.add(
        actor(user),
        new WithdrawalAddressService.Input(asset, network, address, memo, label, code));
    return "redirect:/trade/security";
  }

  @PostMapping("/addresses/{id}/revoke")
  public String revoke(Authentication user, @PathVariable UUID id, @RequestParam String code) {
    addresses.revoke(actor(user), id, code);
    return "redirect:/trade/security";
  }

  @ExceptionHandler({ResponseStatusException.class, IllegalArgumentException.class})
  public org.springframework.web.servlet.ModelAndView rejected(RuntimeException error) {
    String code =
        error instanceof ResponseStatusException response ? response.getReason() : "INPUT";
    String message =
        switch (code == null ? "UNKNOWN" : code) {
          case "FRESH_LOGIN_REQUIRED" -> "다시 로그인한 뒤 5분 이내에 OTP 설정을 시작하세요.";
          case "OTP_INVALID_OR_USED" -> "코드가 틀렸거나 이미 사용됐습니다. 인증 앱의 번호가 바뀐 뒤 다시 입력하세요.";
          case "OTP_RETRY_AFTER_LOCK" -> "반복 실패로 잠겼습니다. 첫 실패부터 15분이 지난 뒤 다시 시도하세요.";
          case "OTP_SETUP_REQUIRED_OR_CLOSED" -> "OTP 설정이 없거나 만료·완료된 상태입니다. 주소 보안 화면에서 상태를 확인하세요.";
          case "OTP_ALREADY_ENABLED" -> "OTP가 이미 등록되어 있습니다. 기존 인증 앱을 사용하세요.";
          case "OTP_SETUP_WAIT" -> "설정 키를 다시 받으려면 이전 발급부터 60초 기다려 주세요.";
          case "ADDRESS_ALREADY_REGISTERED" -> "이미 등록된 주소입니다. 목록에서 사용 가능 시각을 확인하세요.";
          case "ADDRESS_LIMIT_REACHED" -> "주소는 최대 20개입니다. 사용하지 않는 주소를 삭제한 뒤 다시 등록하세요.";
          case "ADDRESS_NOT_FOUND" -> "본인의 등록된 주소를 찾지 못했습니다. 목록을 새로 확인하세요.";
          case "WITHDRAWAL_SECURITY_DISABLED" -> "이 환경에서는 주소 보안 기능이 꺼져 있습니다.";
          case "INPUT" -> "자산·네트워크·주소·메모와 입력 길이를 확인하세요.";
          default -> "로그인과 고객 계정 상태를 확인하세요.";
        };
    var view = new org.springframework.web.servlet.ModelAndView("customer/security-error");
    view.setStatus(
        error instanceof ResponseStatusException response
            ? response.getStatusCode()
            : HttpStatus.BAD_REQUEST);
    view.addObject("message", message);
    return view;
  }
}
