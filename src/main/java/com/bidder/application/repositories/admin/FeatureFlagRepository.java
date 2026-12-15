package com.bidder.application.repositories.admin;

import com.bidder.application.models.entities.admin.FeatureFlag;
import com.bidder.application.models.enums.admin.EnvironmentType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FeatureFlagRepository extends JpaRepository<FeatureFlag, UUID> {

  Optional<FeatureFlag> findByNameAndEnvironmentType(String name, EnvironmentType environmentType);

  Optional<FeatureFlag> findByNameAndEnvironmentTypeAndActiveIsTrue(
      String name, EnvironmentType environmentType);

  List<FeatureFlag> findAllByEnvironmentTypeOrderByNameAsc(EnvironmentType environmentType);

  List<FeatureFlag> findAllByNameOrderByEnvironmentTypeAsc(String name);

  boolean existsByName(String name);

  long deleteByName(String name);
}
