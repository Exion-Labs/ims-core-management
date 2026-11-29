package com.ims.partner.infrastructure.persistence;

import com.ims.partner.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ManufacturerPartRepository extends JpaRepository<ManufacturerPart, UUID> {

    List<ManufacturerPart> findByPartIdOrderByMpnAsc(UUID partId);

    Page<ManufacturerPart> findByPartIdOrderByMpnAsc(UUID partId, Pageable pageable);

    List<ManufacturerPart> findByManufacturerIdOrderByMpnAsc(UUID manufacturerId);

    Page<ManufacturerPart> findByManufacturerIdOrderByMpnAsc(UUID manufacturerId, Pageable pageable);

    Optional<ManufacturerPart> findByManufacturerIdAndMpnIgnoreCase(UUID manufacturerId, String mpn);

    boolean existsByManufacturerIdAndMpnIgnoreCase(UUID manufacturerId, String mpn);
}
