package com.bidder.application.controllers.admin;

import com.bidder.application.controllers.dtos.request.admin.CreateAppConfigurationRequest;
import com.bidder.application.controllers.dtos.request.admin.CreateFeatureFlagRequest;
import com.bidder.application.controllers.dtos.request.admin.UpdateAppConfigurationRequest;
import com.bidder.application.controllers.dtos.request.admin.UpdateFeatureFlagRequest;
import com.bidder.application.controllers.dtos.response.admin.AppConfigurationResponse;
import com.bidder.application.controllers.dtos.response.admin.FeatureFlagResponse;
import com.bidder.application.controllers.message.ApiResponse;
import com.bidder.application.models.enums.admin.EnvironmentType;
import com.bidder.application.services.admin.AppConfigurationService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/v1")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AppConfigurationController {

  private final AppConfigurationService appConfigurationService;

  /** All settings for one environment; defaults to the environment this app is running as. */
  @GetMapping("/configs")
  public ResponseEntity<ApiResponse<List<AppConfigurationResponse>>> list(
      @RequestParam(required = false) EnvironmentType environment) {
    var env = environment != null ? environment : appConfigurationService.getCurrentEnvironment();
    return ok(
        appConfigurationService.findAll(env).stream().map(AppConfigurationResponse::from).toList());
  }

  /** One setting across every environment. */
  @GetMapping("/configs/{name}")
  public ResponseEntity<ApiResponse<List<AppConfigurationResponse>>> get(
      @PathVariable String name) {
    return ok(
        appConfigurationService.findAllEnvironments(name).stream()
            .map(AppConfigurationResponse::from)
            .toList());
  }

  /** Creates the setting for every environment at once. */
  @PostMapping("/configs")
  public ResponseEntity<ApiResponse<List<AppConfigurationResponse>>> create(
      @RequestBody CreateAppConfigurationRequest request) {
    var rows =
        appConfigurationService.create(
            request.name(), request.config(), request.configsByEnvironment());
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            ApiResponse.<List<AppConfigurationResponse>>builder()
                .data(rows.stream().map(AppConfigurationResponse::from).toList())
                .build());
  }

  /** Changes the value for one environment only. */
  @PutMapping("/configs/{name}/{environment}")
  public ResponseEntity<ApiResponse<AppConfigurationResponse>> update(
      @PathVariable String name,
      @PathVariable EnvironmentType environment,
      @RequestBody UpdateAppConfigurationRequest request) {
    return ok(
        AppConfigurationResponse.from(
            appConfigurationService.update(name, environment, request.config())));
  }

  /** Deletes the setting for every environment; the app falls back to the yaml value. */
  @DeleteMapping("/configs/{name}")
  public ResponseEntity<Void> delete(@PathVariable String name) {
    appConfigurationService.delete(name);
    return ResponseEntity.noContent().build();
  }

  // ---------- feature flags ----------

  /** All flags for one environment; defaults to the environment this app is running as. */
  @GetMapping("/feature-flags")
  public ResponseEntity<ApiResponse<List<FeatureFlagResponse>>> listFeatureFlags(
      @RequestParam(required = false) EnvironmentType environment) {
    var env = environment != null ? environment : appConfigurationService.getCurrentEnvironment();
    return ok(
        appConfigurationService.findAllFeatureFlags(env).stream()
            .map(FeatureFlagResponse::from)
            .toList());
  }

  /** One flag across every environment. */
  @GetMapping("/feature-flags/{name}")
  public ResponseEntity<ApiResponse<List<FeatureFlagResponse>>> getFeatureFlag(
      @PathVariable String name) {
    return ok(
        appConfigurationService.findFeatureFlagAllEnvironments(name).stream()
            .map(FeatureFlagResponse::from)
            .toList());
  }

  /** Creates the flag for every environment at once. */
  @PostMapping("/feature-flags")
  public ResponseEntity<ApiResponse<List<FeatureFlagResponse>>> createFeatureFlag(
      @RequestBody CreateFeatureFlagRequest request) {
    var flags =
        appConfigurationService.createFeatureFlag(
            request.name(), request.enabled(), request.enabledByEnvironment(), request.active());
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            ApiResponse.<List<FeatureFlagResponse>>builder()
                .data(flags.stream().map(FeatureFlagResponse::from).toList())
                .build());
  }

  /** Changes enabled and/or active for one environment only. */
  @PutMapping("/feature-flags/{name}/{environment}")
  public ResponseEntity<ApiResponse<FeatureFlagResponse>> updateFeatureFlag(
      @PathVariable String name,
      @PathVariable EnvironmentType environment,
      @RequestBody UpdateFeatureFlagRequest request) {
    return ok(
        FeatureFlagResponse.from(
            appConfigurationService.updateFeatureFlag(
                name, environment, request.enabled(), request.active())));
  }

  /** Flips an active flag on or off for one environment. */
  @PostMapping("/feature-flags/{name}/{environment}/toggle")
  public ResponseEntity<ApiResponse<FeatureFlagResponse>> toggleFeatureFlag(
      @PathVariable String name, @PathVariable EnvironmentType environment) {
    return ok(
        FeatureFlagResponse.from(appConfigurationService.toggleFeatureFlag(name, environment)));
  }

  /** Deletes the flag for every environment. */
  @DeleteMapping("/feature-flags/{name}")
  public ResponseEntity<Void> deleteFeatureFlag(@PathVariable String name) {
    appConfigurationService.deleteFeatureFlag(name);
    return ResponseEntity.noContent().build();
  }

  private static <T> ResponseEntity<ApiResponse<T>> ok(T data) {
    return ResponseEntity.ok(ApiResponse.<T>builder().data(data).build());
  }
}
