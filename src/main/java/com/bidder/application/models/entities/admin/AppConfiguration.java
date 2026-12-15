package com.bidder.application.models.entities.admin;

import com.bidder.application.models.entities.BaseEntity;
import com.bidder.application.models.enums.admin.EnvironmentType;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import lombok.*;

/**
 * One row per (name, environment). Local and prod share one database, so each running app only
 * reads the rows for its own environment (app.environment in the profile yaml).
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Entity
@Table(
    name = "app_configuration",
    schema = "admin",
    uniqueConstraints = @UniqueConstraint(columnNames = {"name", "environment_type"}))
public class AppConfiguration extends BaseEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @NotNull
  @Column(nullable = false)
  private String name;

  @NotNull
  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private EnvironmentType environmentType;

  @NotNull
  @Column(nullable = false, columnDefinition = "text")
  private String config;
}
