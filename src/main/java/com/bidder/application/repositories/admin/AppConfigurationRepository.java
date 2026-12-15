package com.bidder.application.repositories.admin;

import com.bidder.application.models.entities.admin.AppConfiguration;
import com.bidder.application.models.enums.admin.EnvironmentType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppConfigurationRepository extends JpaRepository<AppConfiguration, UUID> {

  Optional<AppConfiguration> findByNameAndEnvironmentType(
      String name, EnvironmentType environmentType);

  List<AppConfiguration> findAllByEnvironmentTypeOrderByNameAsc(EnvironmentType environmentType);

  List<AppConfiguration> findAllByNameOrderByEnvironmentTypeAsc(String name);

  boolean existsByName(String name);

  long deleteByName(String name);
}
