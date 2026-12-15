package com.bidder.application.controllers.dtos.response.admin;

import com.bidder.application.models.entities.admin.AppConfiguration;
import com.bidder.application.models.enums.admin.EnvironmentType;
import java.time.Instant;

public record AppConfigurationResponse(
    String name, EnvironmentType environmentType, String config, Instant updatedAt) {

  public static AppConfigurationResponse from(AppConfiguration row) {
    return new AppConfigurationResponse(
        row.getName(), row.getEnvironmentType(), row.getConfig(), row.getUpdatedAt());
  }
}
