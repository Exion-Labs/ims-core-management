package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.Appointment;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AppointmentRepository extends JpaRepository<Appointment, UUID>, JpaSpecificationExecutor<Appointment> {

    @Query("""
            select a.scheduledAt from Appointment a
            where a.scheduledAt >= :from
              and a.scheduledAt < :to
              and a.status <> 'CANCELLED'
            order by a.scheduledAt asc
            """)
    List<Instant> findActiveScheduledAtsInRange(
            @Param("from") Instant from,
            @Param("to") Instant to
    );

    @Query("""
            select a from Appointment a
            where lower(a.reference) like lower(concat('%', :q, '%'))
               or lower(a.serviceTitle) like lower(concat('%', :q, '%'))
               or lower(coalesce(a.guestName, '')) like lower(concat('%', :q, '%'))
               or lower(coalesce(a.guestPhone, '')) like lower(concat('%', :q, '%'))
               or lower(coalesce(a.assignedLead, '')) like lower(concat('%', :q, '%'))
               or lower(coalesce(a.location, '')) like lower(concat('%', :q, '%'))
            order by a.scheduledAt desc
            """)
    List<Appointment> searchQuick(@Param("q") String q, Pageable pageable);
}
