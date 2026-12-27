package com.ims.identity.infrastructure.persistence;

import com.ims.identity.domain.model.DashboardBlueprint;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface DashboardBlueprintRepository extends JpaRepository<DashboardBlueprint, UUID> {
    Optional<DashboardBlueprint> findByUserIdIsNull();
    Optional<DashboardBlueprint> findByUserId(UUID userId);
}
