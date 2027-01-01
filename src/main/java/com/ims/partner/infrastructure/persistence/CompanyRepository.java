package com.ims.partner.infrastructure.persistence;

import com.ims.partner.domain.model.*;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CompanyRepository extends JpaRepository<Company, UUID>, JpaSpecificationExecutor<Company> {

    List<Company> findAllByOrderByNameAsc();

    Optional<Company> findByNameIgnoreCase(String name);

    Optional<Company> findByWalkInTrue();

    Optional<Company> findByWalkInSupplierTrue();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Company c where c.id = :id")
    Optional<Company> lockById(@Param("id") UUID id);

    boolean existsByNameIgnoreCase(String name);
}
