package com.ims.catalog.infrastructure.persistence;

import com.ims.catalog.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PartRepository extends JpaRepository<Part, UUID>, JpaSpecificationExecutor<Part> {

    Optional<Part> findByIpnAndRevision(String ipn, String revision);

    Optional<Part> findFirstByIpnIgnoreCaseOrderByRevisionAsc(String ipn);

    Optional<Part> findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(String ipn, String revision);

    boolean existsByIpnAndRevision(String ipn, String revision);

    boolean existsByCategoryId(UUID categoryId);

    long countByCategoryId(UUID categoryId);

    List<Part> findByVariantOfIdOrderByIpnAsc(UUID variantOfId);

    Page<Part> findByVariantOfIdOrderByIpnAsc(UUID variantOfId, Pageable pageable);

    List<Part> findByRevisionOfIdOrderByRevisionAsc(UUID revisionOfId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Part p set p.categoryId = :newCategoryId where p.categoryId = :oldCategoryId")
    int reassignCategory(@Param("oldCategoryId") UUID oldCategoryId, @Param("newCategoryId") UUID newCategoryId);

    @Query("select p.categoryId, count(p) from Part p where p.categoryId is not null group by p.categoryId")
    List<Object[]> countPartsGroupedByCategory();

    @Query("select p from Part p where lower(p.ipn) like lower(concat('%', :q, '%')) or lower(p.name) like lower(concat('%', :q, '%')) or trgm_match(p.name, :q) = true order by case when upper(p.ipn) = upper(:q) then 0 when upper(p.ipn) like concat(upper(:q), '%') then 1 when lower(p.ipn) like lower(concat('%', :q, '%')) then 2 else 3 end, similarity(p.name, :q) desc, p.ipn asc")
    List<Part> searchByKeyword(@Param("q") String q, Pageable pageable);

    @Query("select p.id from Part p where lower(p.ipn) like lower(concat('%', :q, '%')) or lower(p.name) like lower(concat('%', :q, '%'))")
    List<UUID> findMatchingPartIds(@Param("q") String q, Pageable pageable);

    @Query("select p from Part p where lower(jsonb_text(p.metadata, 'legacyIpn')) = lower(:legacyIpn) and lower(p.revision) = lower(:revision) order by p.createdAt asc")
    List<Part> findByLegacyIpnAndRevisionIgnoreCase(@Param("legacyIpn") String legacyIpn, @Param("revision") String revision, Pageable pageable);

    @Query("select p from Part p where lower(jsonb_text(p.metadata, 'legacyIpn')) = lower(:legacyIpn) order by p.revision asc, p.createdAt asc")
    List<Part> findByLegacyIpnIgnoreCase(@Param("legacyIpn") String legacyIpn, Pageable pageable);
}
