package com.ims.partner.infrastructure.persistence;

import com.ims.partner.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SupplierPartRepository extends JpaRepository<SupplierPart, UUID> {

    /** Leaves out the shared walk-in supplier, which is not a source that a buyer can choose or compare. */
    @Query("""
            select sp from SupplierPart sp
            where sp.partId = :partId
              and not exists (select 1 from Company c where c.id = sp.supplierId and c.walkInSupplier = true)
            order by sp.sku asc
            """)
    Page<SupplierPart> findRegisteredByPartId(@Param("partId") UUID partId, Pageable pageable);

    Optional<SupplierPart> findFirstBySupplierIdAndPartId(UUID supplierId, UUID partId);

    List<SupplierPart> findBySupplierIdOrderBySkuAsc(UUID supplierId);

    @Query("""
            select sp from SupplierPart sp
            where sp.supplierId = :supplierId
              and (:q is null or :q = ''
                   or lower(sp.sku) like lower(concat('%', :q, '%'))
                   or lower(coalesce(sp.description, '')) like lower(concat('%', :q, '%'))
                   or exists (
                       select 1 from com.ims.catalog.domain.model.Part p
                       where p.id = sp.partId
                         and (lower(p.ipn) like lower(concat('%', :q, '%'))
                              or lower(p.name) like lower(concat('%', :q, '%')))
                   ))
            order by sp.sku asc
            """)
    Page<SupplierPart> findBySupplierIdWithQuery(@Param("supplierId") UUID supplierId, @Param("q") String q, Pageable pageable);

    Optional<SupplierPart> findBySupplierIdAndSkuIgnoreCase(UUID supplierId, String sku);

    boolean existsBySupplierIdAndSkuIgnoreCase(UUID supplierId, String sku);

    Optional<SupplierPart> findByCustomBarcode(String customBarcode);

    List<SupplierPart> findTop2ByCustomBarcodeIgnoreCase(String customBarcode);
}
