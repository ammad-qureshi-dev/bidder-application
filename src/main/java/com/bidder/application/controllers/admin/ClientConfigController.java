package com.bidder.application.controllers.admin;

import com.bidder.application.controllers.message.ApiResponse;
import com.bidder.application.services.admin.AppConfigurationService;
import com.bidder.application.services.admin.AppConfigurationService.ClientConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only, public view of the flags and config the frontend needs. Whitelisted (no login), so it
 * returns only names starting with {@code frontend.}, resolved for this app's environment. Manage
 * them through the admin endpoints; never give a secret a {@code frontend.} name.
 */
@RestController
@RequestMapping("/api/v1/client-config")
@RequiredArgsConstructor
public class ClientConfigController {

  private final AppConfigurationService appConfigurationService;

  @GetMapping
  public ResponseEntity<ApiResponse<ClientConfig>> get() {
    return ResponseEntity.ok(
        ApiResponse.<ClientConfig>builder()
            .data(appConfigurationService.getClientConfig())
            .build());
  }
}
