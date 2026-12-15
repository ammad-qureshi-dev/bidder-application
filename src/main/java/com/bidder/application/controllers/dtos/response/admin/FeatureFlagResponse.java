package com.bidder.application.controllers.dtos.response.admin;

import com.bidder.application.models.entities.admin.FeatureFlag;
import com.bidder.application.models.enums.admin.EnvironmentType;
import java.time.Instant;

public record FeatureFlagResponse(
    String name,
    EnvironmentType environmentType,
    boolean enabled,
    boolean active,
    Instant updatedAt) {

  public static FeatureFlagResponse from(FeatureFlag flag) {
    return new FeatureFlagResponse(
        flag.getName(),
        flag.getEnvironmentType(),
        flag.isEnabled(),
        flag.isActive(),
        flag.getUpdatedAt());
  }
}
