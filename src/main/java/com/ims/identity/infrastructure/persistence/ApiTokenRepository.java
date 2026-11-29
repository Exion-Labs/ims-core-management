package com.ims.identity.infrastructure.persistence;

import com.ims.identity.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiTokenRepository extends JpaRepository<ApiToken, UUID> {
    Optional<ApiToken> findByTokenHash(String tokenHash);
    List<ApiToken> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    Page<ApiToken> findByTenantIdOrderByCreatedAtDesc(UUID tenantId, Pageable pageable);
    Optional<ApiToken> findByTenantIdAndId(UUID tenantId, UUID id);
}
