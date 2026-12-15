package com.bidder.application.models.entities.admin;

import com.bidder.application.models.entities.BaseEntity;
import com.bidder.application.models.enums.admin.EnvironmentType;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import lombok.*;

/**
 * One row per (name, environment), like {@link AppConfiguration}: local and prod share one
 * database, so each running app only reads the flags for its own environment (app.environment).
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Entity
@Table(
    name = "feature_flag",
    schema = "admin",
    uniqueConstraints = @UniqueConstraint(columnNames = {"name", "environment_type"}))
public class FeatureFlag extends BaseEntity {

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

  // field names drive derived queries: findBy...EnabledIsTrue / ...ActiveIsTrue
  private boolean enabled;

  // an inactive flag is retired: it reads as off and can't be toggled until reactivated
  private boolean active;
}
