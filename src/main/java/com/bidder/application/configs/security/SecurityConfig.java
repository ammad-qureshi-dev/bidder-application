/* (C) 2025
bidder.app */
package com.bidder.application.configs.security;

import com.bidder.application.controllers.filters.JwtAuthenticationFilter;
import com.bidder.application.services.admin.AppConfigurationService;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
@EnableMethodSecurity
public class SecurityConfig {

  private final JwtAuthenticationFilter jwtAuthenticationFilter;

  private final List<String> whitelistEndpoints;

  private final AppConfigurationService appConfigurationService;

  // under /identity-and-auth/api/v1/auth/** (public) but they act on the logged-in user
  private static final String[] AUTHENTICATED_AUTH_ENDPOINTS = {
    "/identity-and-auth/api/v1/auth/account-verification/send-link",
    "/identity-and-auth/api/v1/auth/account-verification/is-verified"
  };

  @Bean
  public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    List<String> permitAllPatterns = new ArrayList<>(whitelistEndpoints);
    permitAllPatterns.addAll(
        List.of(
            "/identity-and-auth/api/v1/auth/**",
            "/api/*/actuator/**",
            "/swagger-ui/**",
            "/v3/api-docs/**",
            "/swagger-ui.html",
            "/v3/api-docs.yaml",
            "/swagger-resources/**"));

    http.cors(cors -> cors.configurationSource(corsConfigurationSource()))
        .csrf(csrf -> csrf.disable())
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(AUTHENTICATED_AUTH_ENDPOINTS)
                    .authenticated()
                    .requestMatchers(permitAllPatterns.toArray(new String[0]))
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
        // CORS headers are already added by the CorsFilter, which runs before these handlers
        .exceptionHandling(
            exceptions ->
                exceptions
                    .authenticationEntryPoint(
                        (request, response, authException) -> {
                          response.setContentType("application/json");
                          response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                        })
                    .accessDeniedHandler(
                        (request, response, accessDeniedException) -> {
                          response.setContentType("application/json");
                          response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        }));

    return http.build();
  }

  // Built per request so a client-url change in the database applies without a restart
  // (lookups are cached for a minute).
  @Bean
  public CorsConfigurationSource corsConfigurationSource() {
    return request -> {
      CorsConfiguration config = new CorsConfiguration();
      // origins must match the browser's Origin header exactly; getClientUrls() trims them
      config.setAllowedOrigins(appConfigurationService.getClientUrls());
      config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
      config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Requested-With"));
      config.setAllowCredentials(true);
      config.setExposedHeaders(List.of("Authorization"));
      return config;
    };
  }
}
