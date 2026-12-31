package com.ims.fulfillment.application;

import com.ims.collaboration.spi.SearchContributor;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.fulfillment.domain.model.Appointment;
import com.ims.fulfillment.infrastructure.persistence.AppointmentRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AppointmentSearchContributor implements SearchContributor {

    private final AppointmentRepository appointmentRepository;
    private final EntitlementFacade entitlementFacade;

    public AppointmentSearchContributor(
            AppointmentRepository appointmentRepository,
            EntitlementFacade entitlementFacade
    ) {
        this.appointmentRepository = appointmentRepository;
        this.entitlementFacade = entitlementFacade;
    }

    @Override
    public List<SearchHit> search(String query) {
        if (!entitlementFacade.getEffectiveForCurrentTenant().isEnabled(Feature.APPOINTMENTS)) {
            return List.of();
        }
        List<Appointment> hits = appointmentRepository.searchQuick(query, PageRequest.of(0, 5));
        return hits.stream()
                .map(a -> new SearchHit(
                        "Appointments",
                        a.getId().toString(),
                        a.getReference() + " — " + a.getServiceTitle(),
                        a.getStatus() + (a.getAssignedLead() != null ? " · " + a.getAssignedLead() : ""),
                        "/sales/appointments?q=" + a.getReference()
                ))
                .toList();
    }
}
