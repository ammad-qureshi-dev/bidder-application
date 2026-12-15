package com.bidder.application.controllers.dtos.request.admin;

import com.bidder.application.models.enums.admin.EnvironmentType;
import java.util.Map;

/**
 * Creates a flag for every environment. enabled (default false) applies to any environment not
 * listed in enabledByEnvironment; active defaults to true. e.g. {"name": "send-notifications",
 * "enabledByEnvironment": {"PRODUCTION": true}} is on in prod and off everywhere else.
 */
public record CreateFeatureFlagRequest(
    String name,
    Boolean enabled,
    Map<EnvironmentType, Boolean> enabledByEnvironment,
    Boolean active) {}
