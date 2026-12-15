/* (C) 2026
bidder.app */
package com.bidder.application.services.auth;

import com.bidder.application.configs.admin.AppConfig;
import com.bidder.application.configs.kafka.EventTopics;
import com.bidder.application.controllers.dtos.request.auth.PasswordResetLinkRequest;
import com.bidder.application.controllers.dtos.request.auth.TokenRequest;
import com.bidder.application.models.entities.auth.AccessToken;
import com.bidder.application.models.entities.auth.AppUser;
import com.bidder.application.models.enums.auth.TokenType;
import com.bidder.application.repositories.auth.AccessTokenRepository;
import com.bidder.application.repositories.auth.AppUserRepository;
import com.bidder.application.services.admin.AppConfigurationService;
import com.bidder.application.utils.auth.HashingUtil;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import models.ContactType;
import models.TemplateName;
import models.dtos.request.NotifyRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordService {

  private static final String PASSWORD_REGEX =
      "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[^A-Za-z0-9]).{8,}$";
  private static final Pattern PATTERN = Pattern.compile(PASSWORD_REGEX);

  private static final Pattern EMAIL_PATTERN =
      Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
  private static final Pattern PHONE_PATTERN = Pattern.compile("^\\+?[1-9]\\d{7,14}$");

  private final AppUserService appUserService;
  private final AppConfigurationService appConfigurationService;
  private final AppUserRepository appUserRepository;
  private final AccessTokenRepository accessTokenRepository;
  private final KafkaTemplate<String, Object> kafkaTemplate;

  public void sendPasswordResetLink(PasswordResetLinkRequest request) {
    var contact = request.contact();
    var contactType = determineContactType(contact);

    AppUser appUser;
    if (ContactType.EMAIL.equals(contactType)) {
      appUser = appUserRepository.findByEmail(contact).orElseThrow();
    } else {
      appUser = appUserRepository.findByPhoneNumber(contact).orElseThrow();
    }

    Map<ContactType, String> recipientConfig;
    if (ContactType.PHONE.equals(contactType)) {
      recipientConfig = Map.of(contactType, appUser.getPhoneNumber());
    } else {
      recipientConfig = Map.of(contactType, appUser.getEmail());
    }

    var token = generateAndSaveToken(appUser, TokenType.PASSWORD_RESET, passwordResetExpiry());

    if (token.isEmpty()) {
      log.info("Password Reset Token already exists for app-user with id = {}", appUser.getId());
      return;
    }

    var resetUrl = appConfigurationService.getClientUrl() + "/password/reset?token=" + token.get();
    kafkaTemplate.send(
        EventTopics.NOTIFICATION.getTopic(),
        new NotifyRequest(
            appUser.getId(),
            TemplateName.PASSWORD_RESET_LINK_SENT,
            recipientConfig,
            Map.of(
                "fullName",
                appUser.getFullName(),
                "expiryMinutes",
                passwordResetExpiry() / 60,
                "resetUrl",
                resetUrl)));
  }

  public void resetPassword(String token, TokenRequest request) throws IllegalAccessException {
    var hashedToken = HashingUtil.generateHash(token);
    var passwordResetTokenResult =
        accessTokenRepository.findByToken(hashedToken, TokenType.PASSWORD_RESET);

    if (passwordResetTokenResult.isEmpty()) {
      log.error("Access Token not found for incoming token: {}", token);
      throw new IllegalAccessException("Invalid Access");
    }

    var resetToken = passwordResetTokenResult.get();

    var appUser = resetToken.getAppUser();

    validateClientToken(resetToken, token, TokenType.PASSWORD_RESET);

    var hashedPassword = HashingUtil.generateHash(request.password());
    appUser.setPassword(hashedPassword);
    appUserRepository.save(appUser);
    log.info("Password successfully reset for app-user-id = {}", appUser.getId());

    accessTokenRepository.delete(resetToken);

    kafkaTemplate.send(
        EventTopics.NOTIFICATION.getTopic(),
        new NotifyRequest(
            appUser.getId(),
            TemplateName.PASSWORD_UPDATED,
            appUserService.getPreferredContactType(appUser),
            Map.of("fullName", appUser.getFullName())));
  }

  public boolean isValidPassword(String password) {
    if (appConfigurationService.getRequired(AppConfig.ALLOW_SIMPLE_PASSWORD, Boolean.class)) {
      return true;
    }

    if (password == null) {
      return false;
    }

    return PATTERN.matcher(password).matches();
  }

  public static boolean passwordsMatch(String basePwd, String inputPwd) {
    var hashedInputPwd = HashingUtil.generateHash(inputPwd);
    return hashedInputPwd.equals(basePwd);
  }

  private void sendPasswordLinkByEmail(@NotNull String email) {
    var appUser = appUserRepository.findByEmail(email);

    if (appUser.isEmpty()) {
      return;
    }

    var token =
        generateAndSaveToken(appUser.get(), TokenType.PASSWORD_RESET, passwordResetExpiry());

    if (token.isEmpty()) {
      log.info("Password Reset Token already exists for {}", email);
      return;
    }

    var resetUrl = appConfigurationService.getClientUrl() + "/password/reset?token=" + token.get();

    // ToDo: kafka event for password_reset
  }

  /**
   * Generates and saves a hashed token for the user. If a token already exists, it will return
   * nothing. A new token will return a value
   *
   * @param appUser
   * @return token if newly created, return nothing if a token already exists and is unexpired
   */
  public Optional<String> generateAndSaveToken(
      AppUser appUser, TokenType tokenType, int expirySeconds) {
    var currentToken = accessTokenRepository.findByAppUserId(appUser.getId(), tokenType);

    if (currentToken.isPresent()) {
      var token = currentToken.get();

      // If the current token is expired, delete and create a new one
      if (token.isExpired()) {
        accessTokenRepository.delete(token);
      } else {
        return Optional.empty();
      }
    }

    var token = HashingUtil.generateToken();
    var passwordResetToken =
        AccessToken.builder()
            .appUser(appUser)
            .token(HashingUtil.generateHash(token))
            .expiresAt(Instant.now().plusSeconds(expirySeconds))
            .tokenType(tokenType)
            .build();
    accessTokenRepository.save(passwordResetToken);
    return Optional.of(token);
  }

  private AppUser getAppUserByContactMethod(TokenRequest request) {
    if (ContactType.EMAIL.equals(request.contactMethod())) {
      return appUserService.getAppUserByEmail(request.email());
    } else if (ContactType.PHONE.equals(request.contactMethod())) {
      return appUserService.getAppUserByPhoneNumber(request.phoneNumber());
    } else {
      throw new RuntimeException("Method selected does not exist, user not found");
    }
  }

  private void validateClientToken(AccessToken token, String clientToken, TokenType tokenType)
      throws IllegalAccessException {
    if (token.isExpired()) {
      log.error("Stored token expired for incoming token: {}", clientToken);
      throw new IllegalAccessException("Link Expired");
    }

    var hashedIncomingToken = HashingUtil.generateHash(clientToken);
    if (!token.getToken().equals(hashedIncomingToken) || !token.getTokenType().equals(tokenType)) {
      log.error("Tokens don't match{}", clientToken);
      throw new IllegalAccessException("Invalid Token");
    }
  }

  private static ContactType determineContactType(String contact) {
    if (contact == null || contact.isBlank()) {
      throw new IllegalStateException("No contact type provided");
    }

    String trimmed = contact.trim();

    if (EMAIL_PATTERN.matcher(trimmed).matches()) {
      return ContactType.EMAIL;
    }

    // Normalise common phone formatting (spaces, dashes, dots, parentheses) before
    // matching
    String normalisedPhone = trimmed.replaceAll("[\\s().-]", "");
    if (PHONE_PATTERN.matcher(normalisedPhone).matches()) {
      return ContactType.PHONE;
    }

    throw new IllegalStateException("Contact format not applicable");
  }

  private int passwordResetExpiry() {
    return appConfigurationService.getRequired(AppConfig.PASSWORD_RESET_EXPIRY, Integer.class);
  }
}
