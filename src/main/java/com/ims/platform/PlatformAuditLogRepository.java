package com.ims.platform;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Insert-only and read-only repository for PlatformAuditLog.
 * Intentionally does NOT extend JpaRepository/CrudRepository so delete* methods do not exist.
 */
public interface PlatformAuditLogRepository extends Repository<PlatformAuditLog, UUID>, JpaSpecificationExecutor<PlatformAuditLog> {

    PlatformAuditLog save(PlatformAuditLog log);

    Optional<PlatformAuditLog> findById(UUID id);

    boolean existsByEventKey(String eventKey);

    Page<PlatformAuditLog> findAll(Specification<PlatformAuditLog> spec, Pageable pageable);
}
