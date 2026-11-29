package com.ims.identity.infrastructure.persistence;

import com.ims.identity.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TenantRepository extends JpaRepository<Tenant, UUID> {
    Optional<Tenant> findBySlug(String slug);
    boolean existsBySlug(String slug);

    @Query("select t from Tenant t where (:q is null or :q = '' or lower(t.name) like lower(concat('%', :q, '%')) or lower(t.slug) like lower(concat('%', :q, '%'))) order by t.createdAt desc")
    Page<Tenant> searchPage(@Param("q") String q, Pageable pageable);
}
