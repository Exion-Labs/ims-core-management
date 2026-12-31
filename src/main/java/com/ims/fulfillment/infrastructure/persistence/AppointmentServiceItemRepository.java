package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.AppointmentServiceItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AppointmentServiceItemRepository extends JpaRepository<AppointmentServiceItem, UUID> {
    List<AppointmentServiceItem> findByAppointmentIdOrderBySortOrderAsc(UUID appointmentId);
    List<AppointmentServiceItem> findByAppointmentIdInOrderBySortOrderAsc(Collection<UUID> appointmentIds);
}
