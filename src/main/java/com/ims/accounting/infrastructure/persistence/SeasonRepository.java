package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.Season;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SeasonRepository extends JpaRepository<Season, UUID> {

    List<Season> findAllByOrderByStartDateDescNameAsc();

    boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);
}
