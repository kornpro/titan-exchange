package com.titanexchange.customer;

import com.titanexchange.api.CustomerOrderMapper;
import com.titanexchange.bitcoin.*;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
@ConditionalOnProperty(name = "titan.customer-web.enabled", havingValue = "true")
public class CustomerBitcoinController {
  private final CustomerWebIdentity identity;
  private final CustomerOrderMapper identities;
  private final ObjectProvider<BitcoinAddressService> bitcoin;

  public CustomerBitcoinController(
      CustomerWebIdentity identity,
      CustomerOrderMapper identities,
      ObjectProvider<BitcoinAddressService> bitcoin) {
    this.identity = identity;
    this.identities = identities;
    this.bitcoin = bitcoin;
  }

  @GetMapping("/trade/bitcoin")
  String page(Authentication user, Model model) {
    identity.jwt(user, "deposits:read");
    model.addAttribute("bitcoinEnabled", bitcoin.getIfAvailable() != null);
    return "customer/bitcoin";
  }

  @GetMapping("/trade/api/bitcoin/status")
  @ResponseBody
  BitcoinRpc.NodeStatus status(Authentication user) {
    identity.jwt(user, "deposits:read");
    return service().status();
  }

  @PostMapping("/trade/api/bitcoin/address")
  @ResponseBody
  BitcoinAddressMapper.Address issue(Authentication user) {
    var jwt = identity.jwt(user, "deposits:write");
    String actor = identities.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (actor == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return service().issue(UUID.fromString(actor));
  }

  private BitcoinAddressService service() {
    var service = bitcoin.getIfAvailable();
    if (service == null)
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "REGTEST_DISABLED");
    return service;
  }
}
