package com.bidder.application.controllers.dtos.request.admin;

import com.bidder.application.models.enums.admin.EnvironmentType;
import java.util.Map;

/**
 * Creates a setting for every environment. config is used for any environment not listed in
 * configsByEnvironment; e.g. {"name": "token-expiry-password-reset", "config": "300"} or {"name":
 * "auth-admin-email", "configsByEnvironment": {"DEVELOPMENT": "a@x.com", "PRODUCTION": "b@x.com"}}.
 */
public record CreateAppConfigurationRequest(
    String name, String config, Map<EnvironmentType, String> configsByEnvironment) {}
