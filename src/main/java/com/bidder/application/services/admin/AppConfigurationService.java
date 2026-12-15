package com.bidder.application.services.admin;

import com.bidder.application.configs.admin.AppConfig;
import com.bidder.application.models.entities.admin.AppConfiguration;
import com.bidder.application.models.entities.admin.FeatureFlag;
import com.bidder.application.models.enums.admin.EnvironmentType;
import com.bidder.application.repositories.admin.AppConfigurationRepository;
import com.bidder.application.repositories.admin.FeatureFlagRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads settings from admin.app_configuration for this app's environment (app.environment), falling
 * back to the yaml/env-var value of the same name when there is no row.
 *
 * <p>Don't store secrets (jwt.secret, DB or Kafka credentials) here: anyone who can read the table
 * could use them. Keep those in env vars.
 */
@Slf4j
@Service
public class AppConfigurationService {

  // Local and prod share the database, so a change made by the other app can't clear this cache;
  // the TTL bounds how long a stale value can be served.
  private static final Duration CACHE_TTL = Duration.ofSeconds(60);

  private final AppConfigurationRepository repository;
  private final FeatureFlagRepository featureFlagRepository;
  private final Environment environment;
  private final EnvironmentType currentEnvironment;
  private final Map<String, CachedValue<String>> cache = new ConcurrentHashMap<>();
  private final Map<String, CachedValue<Boolean>> featureFlagCache = new ConcurrentHashMap<>();

  public AppConfigurationService(
      AppConfigurationRepository repository,
      FeatureFlagRepository featureFlagRepository,
      Environment environment,
      @Value("${app.environment}") EnvironmentType currentEnvironment) {
    this.repository = repository;
    this.featureFlagRepository = featureFlagRepository;
    this.environment = environment;
    this.currentEnvironment = currentEnvironment;
  }

  public EnvironmentType getCurrentEnvironment() {
    return currentEnvironment;
  }

  // ToDo: replace with REDIS lookup
  /** The value for this environment: the table row if there is one, else the yaml property. */
  public Optional<String> get(String name) {
    var cached = cache.get(name);
    if (cached == null || cached.isExpired()) {
      var fromDb =
          repository
              .findByNameAndEnvironmentType(name, currentEnvironment)
              .map(AppConfiguration::getConfig);
      cached = new CachedValue<>(fromDb, Instant.now());
      cache.put(name, cached);
    }

    return cached.value().or(() -> Optional.ofNullable(environment.getProperty(name)));
  }

  /** Like {@link #get(String)}, converted to the given type (Integer, Boolean, Duration, ...). */
  public <T> Optional<T> get(String name, Class<T> type) {
    return get(name)
        .map(value -> DefaultConversionService.getSharedInstance().convert(value, type));
  }

  public <T> T get(String name, Class<T> type, T defaultValue) {
    return get(name, type).orElse(defaultValue);
  }

  /** A required setting for this environment; throws if it has no row (and no yaml value). */
  public String getRequired(AppConfig config) {
    return get(config.getKey())
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "Missing configuration " + config.getKey() + " for " + currentEnvironment));
  }

  public <T> T getRequired(AppConfig config, Class<T> type) {
    return DefaultConversionService.getSharedInstance().convert(getRequired(config), type);
  }

  /** Allowed frontend origins (client-url is comma-separated), without trailing slashes. */
  public List<String> getClientUrls() {
    return Arrays.stream(getRequired(AppConfig.CLIENT_URL).split(","))
        .map(String::trim)
        .filter(url -> !url.isEmpty())
        .map(url -> url.replaceAll("/+$", ""))
        .toList();
  }

  /** The frontend base URL used to build links in emails: the first client-url. */
  public String getClientUrl() {
    var urls = getClientUrls();
    if (urls.isEmpty()) {
      throw new IllegalStateException(
          "Configuration client-url is empty for " + currentEnvironment);
    }
    return urls.get(0);
  }

  public List<AppConfiguration> findAll(EnvironmentType environmentType) {
    return repository.findAllByEnvironmentTypeOrderByNameAsc(environmentType);
  }

  public List<AppConfiguration> findAllEnvironments(String name) {
    var rows = repository.findAllByNameOrderByEnvironmentTypeAsc(name);
    if (rows.isEmpty()) {
      throw new NoSuchElementException("No configuration named " + name);
    }
    return rows;
  }

  /**
   * Creates the setting for every environment at once. Each environment gets its value from
   * configsByEnvironment, or defaultConfig when the map has no entry for it.
   */
  @Transactional
  public List<AppConfiguration> create(
      String name, String defaultConfig, Map<EnvironmentType, String> configsByEnvironment) {
    if (name == null || name.isBlank()) {
      throw new IllegalStateException("Configuration name is required");
    }
    if (repository.existsByName(name)) {
      throw new IllegalStateException("Configuration " + name + " already exists");
    }

    var overrides =
        configsByEnvironment != null ? configsByEnvironment : Map.<EnvironmentType, String>of();
    var rows =
        Arrays.stream(EnvironmentType.values())
            .map(
                env -> {
                  var config = overrides.getOrDefault(env, defaultConfig);
                  if (config == null) {
                    throw new IllegalStateException(
                        "No value for "
                            + env
                            + ": pass a default config or one for each environment");
                  }
                  return AppConfiguration.builder()
                      .name(name)
                      .environmentType(env)
                      .config(config)
                      .build();
                })
            .toList();

    var saved = repository.saveAll(rows);
    cache.remove(name);
    log.info("Created configuration {} for {}", name, Arrays.toString(EnvironmentType.values()));
    return saved;
  }

  /** Changes the value for one environment only. */
  @Transactional
  public AppConfiguration update(String name, EnvironmentType environmentType, String config) {
    if (config == null) {
      throw new IllegalStateException("Config value is required");
    }

    var row =
        repository
            .findByNameAndEnvironmentType(name, environmentType)
            .orElseThrow(
                () ->
                    new NoSuchElementException(
                        "No configuration " + name + " for " + environmentType));
    row.setConfig(config);
    cache.remove(name);
    log.info("Updated configuration {} for {}", name, environmentType);
    return row;
  }

  /** Deletes the setting for every environment; reads fall back to the yaml value. */
  @Transactional
  public void delete(String name) {
    if (repository.deleteByName(name) == 0) {
      throw new NoSuchElementException("No configuration named " + name);
    }
    cache.remove(name);
    log.info("Deleted configuration {}", name);
  }

  // ---------- feature flags ----------

  /**
   * Whether a flag is on for this environment. An inactive flag counts as off. With no row, falls
   * back to the yaml property {@code feature-flag.<name>}, else false.
   */
  public boolean isFeatureFlagEnabled(String name) {
    var cached = featureFlagCache.get(name);
    if (cached == null || cached.isExpired()) {
      var fromDb =
          featureFlagRepository
              .findByNameAndEnvironmentType(name, currentEnvironment)
              .map(flag -> flag.isActive() && flag.isEnabled());
      cached = new CachedValue<>(fromDb, Instant.now());
      featureFlagCache.put(name, cached);
    }

    return cached
        .value()
        .orElseGet(() -> environment.getProperty("feature-flag." + name, Boolean.class, false));
  }

  public List<FeatureFlag> findAllFeatureFlags(EnvironmentType environmentType) {
    return featureFlagRepository.findAllByEnvironmentTypeOrderByNameAsc(environmentType);
  }

  public List<FeatureFlag> findFeatureFlagAllEnvironments(String name) {
    var flags = featureFlagRepository.findAllByNameOrderByEnvironmentTypeAsc(name);
    if (flags.isEmpty()) {
      throw new NoSuchElementException("No feature flag named " + name);
    }
    return flags;
  }

  /**
   * Creates the flag for every environment at once. Each environment is on/off per
   * enabledByEnvironment, else defaultEnabled (false when null). active defaults to true.
   */
  @Transactional
  public List<FeatureFlag> createFeatureFlag(
      String name,
      Boolean defaultEnabled,
      Map<EnvironmentType, Boolean> enabledByEnvironment,
      Boolean active) {
    if (name == null || name.isBlank()) {
      throw new IllegalStateException("Feature flag name is required");
    }
    if (featureFlagRepository.existsByName(name)) {
      throw new IllegalStateException("Feature flag " + name + " already exists");
    }

    var overrides =
        enabledByEnvironment != null ? enabledByEnvironment : Map.<EnvironmentType, Boolean>of();
    var fallback = Boolean.TRUE.equals(defaultEnabled);
    var flags =
        Arrays.stream(EnvironmentType.values())
            .map(
                env ->
                    FeatureFlag.builder()
                        .name(name)
                        .environmentType(env)
                        .enabled(overrides.getOrDefault(env, fallback))
                        .active(active == null || active)
                        .build())
            .toList();

    var saved = featureFlagRepository.saveAll(flags);
    featureFlagCache.remove(name);
    log.info("Created feature flag {} for {}", name, Arrays.toString(EnvironmentType.values()));
    return saved;
  }

  /** Changes one environment's flag; null fields keep their current value. */
  @Transactional
  public FeatureFlag updateFeatureFlag(
      String name, EnvironmentType environmentType, Boolean enabled, Boolean active) {
    if (enabled == null && active == null) {
      throw new IllegalStateException("Nothing to update: pass enabled and/or active");
    }

    var flag = getFeatureFlag(name, environmentType);
    if (enabled != null) {
      flag.setEnabled(enabled);
    }
    if (active != null) {
      flag.setActive(active);
    }

    featureFlagCache.remove(name);
    log.info(
        "Updated feature flag {} for {}: enabled={}, active={}",
        name,
        environmentType,
        flag.isEnabled(),
        flag.isActive());
    return flag;
  }

  /** Flips an active flag on or off for one environment and returns it. */
  @Transactional
  public FeatureFlag toggleFeatureFlag(String name, EnvironmentType environmentType) {
    var flag =
        featureFlagRepository
            .findByNameAndEnvironmentTypeAndActiveIsTrue(name, environmentType)
            .orElseThrow(
                () ->
                    new NoSuchElementException(
                        "No active feature flag " + name + " for " + environmentType));

    flag.setEnabled(!flag.isEnabled());
    featureFlagCache.remove(name);
    log.info(
        "Feature flag {} for {} is now {}",
        name,
        environmentType,
        flag.isEnabled() ? "enabled" : "disabled");
    return flag;
  }

  /** Deletes the flag for every environment; isEnabled falls back to the yaml value. */
  @Transactional
  public void deleteFeatureFlag(String name) {
    if (featureFlagRepository.deleteByName(name) == 0) {
      throw new NoSuchElementException("No feature flag named " + name);
    }
    featureFlagCache.remove(name);
    log.info("Deleted feature flag {}", name);
  }

  private FeatureFlag getFeatureFlag(String name, EnvironmentType environmentType) {
    return featureFlagRepository
        .findByNameAndEnvironmentType(name, environmentType)
        .orElseThrow(
            () ->
                new NoSuchElementException("No feature flag " + name + " for " + environmentType));
  }

  // ---------- client (frontend) config ----------

  /** Only names with this prefix are ever served to the frontend, which anyone can read. */
  public static final String CLIENT_PREFIX = "frontend.";

  private volatile CachedValue<ClientConfig> clientConfigCache;

  /** Flags and config for this environment whose names start with {@link #CLIENT_PREFIX}. */
  public record ClientConfig(Map<String, Boolean> featureFlags, Map<String, String> configs) {}

  /**
   * This environment's {@code frontend.*} flags (on only when active and enabled) and config
   * values. Public and unauthenticated, so it's cached like the single-value reads.
   */
  public ClientConfig getClientConfig() {
    var cached = clientConfigCache;
    if (cached == null || cached.isExpired()) {
      var flags = new java.util.TreeMap<String, Boolean>();
      featureFlagRepository.findAllByEnvironmentTypeOrderByNameAsc(currentEnvironment).stream()
          .filter(flag -> flag.getName().startsWith(CLIENT_PREFIX))
          .forEach(flag -> flags.put(flag.getName(), flag.isActive() && flag.isEnabled()));
      var configs = new java.util.TreeMap<String, String>();
      repository.findAllByEnvironmentTypeOrderByNameAsc(currentEnvironment).stream()
          .filter(row -> row.getName().startsWith(CLIENT_PREFIX))
          .forEach(row -> configs.put(row.getName(), row.getConfig()));
      cached = new CachedValue<>(Optional.of(new ClientConfig(flags, configs)), Instant.now());
      clientConfigCache = cached;
    }
    return cached.value().orElseThrow();
  }

  private record CachedValue<T>(Optional<T> value, Instant loadedAt) {
    boolean isExpired() {
      return loadedAt.plus(CACHE_TTL).isBefore(Instant.now());
    }
  }
}
