package com.ims.common.maintenance;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MaintenanceWindowRepository extends JpaRepository<MaintenanceWindow, UUID> {

    Optional<MaintenanceWindow> findFirstByStatusIn(Collection<MaintenanceWindow.Status> statuses);

    List<MaintenanceWindow> findByStatusInOrderByPlannedStartAtDesc(
            Collection<MaintenanceWindow.Status> statuses, Pageable pageable);
}
