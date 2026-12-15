package com.bidder.application.configs.admin;

import lombok.Getter;

/**
 * Keys of settings stored in admin.app_configuration, one row per environment. The table holds the
 * values; change them through /api/admin/v1/configs.
 *
 * <p>Secrets (jwt.secret, DB/Kafka credentials, ADMIN_PWD) stay in env vars, never here.
 */
@Getter
public enum AppConfig {

  // comma-separated origins allowed by CORS; the first one is used to build links in emails
  CLIENT_URL("client-url"),

  // seconds
  PASSWORD_RESET_EXPIRY("token-expiry-password-reset"),
  ACCOUNT_VERIFICATION_EXPIRY("token-expiry-account-verification"),

  ALLOW_SIMPLE_PASSWORD("auth-registration-pwd-allow-simple"),
  ADMIN_EMAIL("auth-admin-email"),

  COOKIES_SECURE("cookies-secure"),
  COOKIES_SAME_SITE("cookies-same-site"),
  COOKIES_HTTP_ONLY("cookies-http-only");

  private final String key;

  AppConfig(String key) {
    this.key = key;
  }
}
