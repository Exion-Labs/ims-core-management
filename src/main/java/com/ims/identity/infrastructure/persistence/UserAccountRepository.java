package com.ims.identity.infrastructure.persistence;

import com.ims.identity.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserAccountRepository extends JpaRepository<UserAccount, UUID> {
    Optional<UserAccount> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);
    Optional<UserAccount> findByInviteTokenHash(String inviteTokenHash);
    Optional<UserAccount> findByResetTokenHash(String resetTokenHash);
    List<UserAccount> findByTenantIdOrderByCreatedAtAsc(UUID tenantId);

    @Query("select u from UserAccount u where u.tenantId = :tenantId and (:q is null or :q = '' or lower(u.email) like lower(concat('%', :q, '%')) or lower(coalesce(u.fullName, '')) like lower(concat('%', :q, '%'))) order by u.createdAt asc")
    Page<UserAccount> searchByTenantId(@Param("tenantId") UUID tenantId, @Param("q") String q, Pageable pageable);

    @Query("select u.tenantId, count(u) from UserAccount u where u.tenantId in :tenantIds group by u.tenantId")
    List<Object[]> countUsersGroupedByTenantId(@Param("tenantIds") Collection<UUID> tenantIds);

    long countByTenantId(UUID tenantId);
    Optional<UserAccount> findByTenantIdAndId(UUID tenantId, UUID id);
    long countByTenantIdAndStatusNot(UUID tenantId, String status);
}
