package com.ims.fulfillment.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.FulfillmentAuditEntry;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.AppointmentSnapshot;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.FeatureNotEnabledException;
import com.ims.fulfillment.domain.model.Appointment;
import com.ims.fulfillment.infrastructure.persistence.AppointmentRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.identity.spi.TenantReadPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.exception.InvalidStateTransitionException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class AppointmentService {

    public record AppointmentView(
            UUID id,
            String reference,
            UUID customerId,
            String customerName,
            String guestName,
            String guestPhone,
            String serviceTitle,
            UUID partId,
            String partName,
            UUID salesOrderId,
            String salesOrderReference,
            Instant scheduledAt,
            int durationMins,
            String assignedLead,
            String location,
            String status,
            Instant arrivedAt,
            Instant completedAt,
            String notes,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record AppointmentCalendarDotsResponse(
            List<String> dates,
            int monthTotal
    ) {}

    public record CreateAppointmentCommand(
            UUID customerId,
            @Size(max = 150) String guestName,
            @Size(max = 40) String guestPhone,
            @NotBlank @Size(max = 255) String serviceTitle,
            UUID partId,
            UUID salesOrderId,
            @NotNull Instant scheduledAt,
            @Min(5) @Max(1440) Integer durationMins,
            @Size(max = 150) String assignedLead,
            @Size(max = 150) String location,
            @Size(max = 2000) String notes
    ) {}

    public record UpdateAppointmentCommand(
            UUID customerId,
            boolean clearCustomer,
            @Size(max = 150) String guestName,
            @Size(max = 40) String guestPhone,
            @Size(max = 255) String serviceTitle,
            UUID partId,
            boolean clearPartId,
            UUID salesOrderId,
            boolean clearSalesOrderId,
            Instant scheduledAt,
            @Min(5) @Max(1440) Integer durationMins,
            @Size(max = 150) String assignedLead,
            @Size(max = 150) String location,
            @Size(max = 2000) String notes
    ) {}

    public record UpdateAppointmentStatusCommand(
            @NotBlank String status,
            @Size(max = 500) String reason
    ) {}

    public record ReopenAppointmentCommand(
            @NotBlank(message = "A reason is required to reopen an appointment")
            @Size(max = 500)
            String reason
    ) {}

    private static final Map<Appointment.Status, Set<Appointment.Status>> ALLOWED_TRANSITIONS = Map.of(
            Appointment.Status.SCHEDULED, Set.of(Appointment.Status.ARRIVED, Appointment.Status.COMPLETED, Appointment.Status.CANCELLED),
            Appointment.Status.ARRIVED, Set.of(Appointment.Status.COMPLETED, Appointment.Status.CANCELLED),
            Appointment.Status.COMPLETED, Set.of(),
            Appointment.Status.CANCELLED, Set.of()
    );

    private final AppointmentRepository appointmentRepository;
    private final SalesOrderRepository salesOrderRepository;
    private final PartnerReadPort partnerReadPort;
    private final CatalogReadPort catalogReadPort;
    private final TenantReadPort tenantReadPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditRecorder auditRecorder;
    private final EntitlementFacade entitlementFacade;

    public AppointmentService(
            AppointmentRepository appointmentRepository,
            SalesOrderRepository salesOrderRepository,
            PartnerReadPort partnerReadPort,
            CatalogReadPort catalogReadPort,
            TenantReadPort tenantReadPort,
            ReferenceSequenceService sequenceService,
            AuditRecorder auditRecorder,
            EntitlementFacade entitlementFacade
    ) {
        this.appointmentRepository = appointmentRepository;
        this.salesOrderRepository = salesOrderRepository;
        this.partnerReadPort = partnerReadPort;
        this.catalogReadPort = catalogReadPort;
        this.tenantReadPort = tenantReadPort;
        this.sequenceService = sequenceService;
        this.auditRecorder = auditRecorder;
        this.entitlementFacade = entitlementFacade;
    }

    @Transactional(readOnly = true)
    public Page<AppointmentView> searchAppointments(
            String q,
            String status,
            UUID customerId,
            Instant from,
            Instant to,
            boolean includeCancelled,
            Pageable pageable
    ) {
        Specification<Appointment> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pattern = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("reference")), pattern),
                        cb.like(cb.lower(root.get("serviceTitle")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("guestName"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("guestPhone"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("assignedLead"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("location"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("notes"), "")), pattern)
                ));
            }
            if (status != null && !status.isBlank()) {
                String normalized = status.trim().toUpperCase(Locale.ROOT);
                predicates.add(cb.equal(root.get("status"), normalized));
            } else if (!includeCancelled) {
                predicates.add(cb.notEqual(root.get("status"), Appointment.Status.CANCELLED.name()));
            }
            if (customerId != null) {
                predicates.add(cb.equal(root.get("customerId"), customerId));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("scheduledAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThan(root.get("scheduledAt"), to));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<Appointment> page = appointmentRepository.findAll(spec, pageable);
        List<Appointment> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(a -> toView(a, null, null, null));
        }

        Set<UUID> customerIds = new LinkedHashSet<>();
        Set<UUID> partIds = new LinkedHashSet<>();
        Set<UUID> soIds = new LinkedHashSet<>();
        for (Appointment a : content) {
            if (a.getCustomerId() != null) customerIds.add(a.getCustomerId());
            if (a.getPartId() != null) partIds.add(a.getPartId());
            if (a.getSalesOrderId() != null) soIds.add(a.getSalesOrderId());
        }

        Map<UUID, PartnerReadPort.CompanySummary> customers = customerIds.isEmpty() ? Map.of() : partnerReadPort.getCompanySummaries(customerIds);
        Map<UUID, CatalogReadPort.PartSummary> parts = partIds.isEmpty() ? Map.of() : catalogReadPort.getPartSummaries(partIds);
        Map<UUID, String> soRefs = soIds.isEmpty() ? Map.of() : loadSalesOrderRefs(soIds);

        return page.map(a -> {
            PartnerReadPort.CompanySummary customer = a.getCustomerId() != null ? customers.get(a.getCustomerId()) : null;
            CatalogReadPort.PartSummary part = a.getPartId() != null ? parts.get(a.getPartId()) : null;
            String soRef = a.getSalesOrderId() != null ? soRefs.get(a.getSalesOrderId()) : null;
            return toView(a, customer != null ? customer.name() : null, part != null ? part.name() : null, soRef);
        });
    }

    @Transactional(readOnly = true)
    public AppointmentCalendarDotsResponse getCalendarDots(Instant from, Instant to, String tz) {
        if (from == null || to == null || !to.isAfter(from)) {
            throw new ValidationException("Valid 'from' and 'to' instants are required with 'to' after 'from'.");
        }
        ZoneId zoneId = resolveZone(tz);
        List<Instant> instants = appointmentRepository.findActiveScheduledAtsInRange(from, to);
        Set<String> dates = new LinkedHashSet<>();
        for (Instant instant : instants) {
            dates.add(ZonedDateTime.ofInstant(instant, zoneId).toLocalDate().toString());
        }
        return new AppointmentCalendarDotsResponse(new ArrayList<>(dates), instants.size());
    }

    @Transactional(readOnly = true)
    public AppointmentView getAppointment(UUID id) {
        Appointment apt = requireAppointment(id);
        return hydrateSingle(apt);
    }

    @Transactional
    public AppointmentView createAppointment(CreateAppointmentCommand cmd) {
        UUID customerId = null;
        String customerName = null;
        String guestName = null;
        String guestPhone = null;

        if (cmd.customerId() != null) {
            PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(cmd.customerId());
            customerId = customer.id();
            customerName = customer.name();
        } else {
            if (!isWalkInEnabled()) {
                throw new FeatureNotEnabledException(Feature.WALK_IN_BOOKINGS);
            }
            guestName = trimToNull(cmd.guestName());
            guestPhone = trimToNull(cmd.guestPhone());
            if (guestName == null) {
                throw new ValidationException("Customer or walk-in guest name is required.");
            }
        }

        if (cmd.partId() != null) {
            catalogReadPort.requirePartSummary(cmd.partId());
        }
        if (cmd.salesOrderId() != null) {
            salesOrderRepository.findById(cmd.salesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found: " + cmd.salesOrderId()));
        }

        Appointment apt = new Appointment();
        apt.setReference(sequenceService.nextReference("APT"));
        apt.setCustomerId(customerId);
        apt.setGuestName(guestName);
        apt.setGuestPhone(guestPhone);
        apt.setServiceTitle(cmd.serviceTitle().trim());
        apt.setPartId(cmd.partId());
        apt.setSalesOrderId(cmd.salesOrderId());
        apt.setScheduledAt(cmd.scheduledAt());
        apt.setDurationMins(cmd.durationMins() != null ? cmd.durationMins() : 60);
        apt.setAssignedLead(trimToNull(cmd.assignedLead()));
        apt.setLocation(trimToNull(cmd.location()));
        apt.setStatus(Appointment.Status.SCHEDULED.name());
        apt.setNotes(trimToNull(cmd.notes()));

        Appointment saved = appointmentRepository.save(apt);
        auditRecorder.record(FulfillmentAuditEntry.createAppointment(toSnapshot(saved, customerName)));
        return hydrateSingle(saved);
    }

    @Transactional
    public AppointmentView updateAppointment(UUID id, UpdateAppointmentCommand cmd) {
        Appointment apt = requireAppointment(id);
        Appointment.Status currentStatus = parseStatus(apt.getStatus());
        if (currentStatus == Appointment.Status.COMPLETED || currentStatus == Appointment.Status.CANCELLED) {
            throw new InvalidStateTransitionException("Appointment " + apt.getReference(), currentStatus.name(), "EDIT");
        }
        String oldCustomerName = resolveCustomerName(apt.getCustomerId());
        AppointmentSnapshot before = toSnapshot(apt, oldCustomerName);

        String customerName = oldCustomerName;
        if (cmd.clearCustomer()) {
            if (!isWalkInEnabled()) {
                throw new FeatureNotEnabledException(Feature.WALK_IN_BOOKINGS);
            }
            apt.setCustomerId(null);
            customerName = null;
        } else if (cmd.customerId() != null && !cmd.customerId().equals(apt.getCustomerId())) {
            PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(cmd.customerId());
            apt.setCustomerId(customer.id());
            apt.setGuestName(null);
            apt.setGuestPhone(null);
            customerName = customer.name();
        }
        if (cmd.guestName() != null && apt.getCustomerId() == null) {
            if (!isWalkInEnabled()) {
                throw new FeatureNotEnabledException(Feature.WALK_IN_BOOKINGS);
            }
            apt.setGuestName(trimToNull(cmd.guestName()));
        }
        if (cmd.guestPhone() != null && apt.getCustomerId() == null) {
            apt.setGuestPhone(trimToNull(cmd.guestPhone()));
        }
        if (apt.getCustomerId() == null && (apt.getGuestName() == null || apt.getGuestName().isBlank())) {
            throw new ValidationException("Customer or walk-in guest name is required.");
        }
        if (cmd.serviceTitle() != null) {
            String title = cmd.serviceTitle().trim();
            if (title.isEmpty()) {
                throw new ValidationException("Service title cannot be blank.");
            }
            apt.setServiceTitle(title);
        }
        if (cmd.clearPartId()) {
            apt.setPartId(null);
        } else if (cmd.partId() != null) {
            catalogReadPort.requirePartSummary(cmd.partId());
            apt.setPartId(cmd.partId());
        }
        if (cmd.clearSalesOrderId()) {
            apt.setSalesOrderId(null);
        } else if (cmd.salesOrderId() != null) {
            salesOrderRepository.findById(cmd.salesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found: " + cmd.salesOrderId()));
            apt.setSalesOrderId(cmd.salesOrderId());
        }
        if (cmd.scheduledAt() != null) {
            apt.setScheduledAt(cmd.scheduledAt());
        }
        if (cmd.durationMins() != null) {
            apt.setDurationMins(cmd.durationMins());
        }
        if (cmd.assignedLead() != null) {
            apt.setAssignedLead(trimToNull(cmd.assignedLead()));
        }
        if (cmd.location() != null) {
            apt.setLocation(trimToNull(cmd.location()));
        }
        if (cmd.notes() != null) {
            apt.setNotes(trimToNull(cmd.notes()));
        }

        Appointment saved = appointmentRepository.save(apt);
        auditRecorder.record(FulfillmentAuditEntry.editAppointment(before, toSnapshot(saved, customerName)));
        return hydrateSingle(saved);
    }

    @Transactional
    public AppointmentView updateStatus(UUID id, UpdateAppointmentStatusCommand cmd) {
        Appointment apt = requireAppointment(id);
        Appointment.Status currentStatus = parseStatus(apt.getStatus());
        Appointment.Status nextStatus = parseStatus(cmd.status());

        if (currentStatus == nextStatus) {
            return hydrateSingle(apt);
        }
        Set<Appointment.Status> allowed = ALLOWED_TRANSITIONS.getOrDefault(currentStatus, Set.of());
        if (!allowed.contains(nextStatus)) {
            throw new InvalidStateTransitionException(
                    "Appointment " + apt.getReference(), currentStatus.name(), nextStatus.name()
            );
        }

        String customerName = resolveCustomerName(apt.getCustomerId());
        AppointmentSnapshot before = toSnapshot(apt, customerName);

        Instant now = Instant.now();
        apt.setStatus(nextStatus.name());
        switch (nextStatus) {
            case SCHEDULED -> {
                apt.setArrivedAt(null);
                apt.setCompletedAt(null);
            }
            case ARRIVED -> {
                if (apt.getArrivedAt() == null) {
                    apt.setArrivedAt(now);
                }
                apt.setCompletedAt(null);
            }
            case COMPLETED -> {
                if (apt.getArrivedAt() == null) {
                    apt.setArrivedAt(now);
                }
                apt.setCompletedAt(now);
            }
            case CANCELLED -> {
                // Keep timestamps if previously recorded for history
            }
        }

        Appointment saved = appointmentRepository.save(apt);
        AuditAction action = nextStatus == Appointment.Status.CANCELLED ? AuditAction.CANCEL : AuditAction.EDIT;
        auditRecorder.record(FulfillmentAuditEntry.appointmentAction(
                action, before, toSnapshot(saved, customerName), trimToNull(cmd.reason())
        ));
        return hydrateSingle(saved);
    }

    @Transactional
    public AppointmentView reopenAppointment(UUID id, ReopenAppointmentCommand cmd) {
        Appointment apt = requireAppointment(id);
        Appointment.Status currentStatus = parseStatus(apt.getStatus());
        if (currentStatus != Appointment.Status.COMPLETED && currentStatus != Appointment.Status.CANCELLED) {
            throw new InvalidStateTransitionException(
                    "Appointment " + apt.getReference(), currentStatus.name(), "REOPEN"
            );
        }
        String reason = trimToNull(cmd.reason());
        if (reason == null) {
            throw new ValidationException("A reason is required to reopen an appointment.");
        }

        String customerName = resolveCustomerName(apt.getCustomerId());
        AppointmentSnapshot before = toSnapshot(apt, customerName);

        apt.setStatus(Appointment.Status.SCHEDULED.name());
        apt.setArrivedAt(null);
        apt.setCompletedAt(null);

        Appointment saved = appointmentRepository.save(apt);
        auditRecorder.record(FulfillmentAuditEntry.appointmentAction(
                AuditAction.EDIT, before, toSnapshot(saved, customerName), "Reopened: " + reason
        ));
        return hydrateSingle(saved);
    }

    private boolean isWalkInEnabled() {
        return entitlementFacade.getEffectiveForCurrentTenant().isEnabled(Feature.WALK_IN_BOOKINGS);
    }

    private String resolveCustomerName(UUID customerId) {
        if (customerId == null) return null;
        PartnerReadPort.CompanySummary summary = partnerReadPort.getCompanySummaries(List.of(customerId)).get(customerId);
        return summary != null ? summary.name() : null;
    }

    private Appointment requireAppointment(UUID id) {
        return appointmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found: " + id));
    }

    private Appointment.Status parseStatus(String raw) {
        try {
            return Appointment.Status.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ValidationException("Invalid appointment status: " + raw);
        }
    }

    private AppointmentView hydrateSingle(Appointment a) {
        String customerName = resolveCustomerName(a.getCustomerId());
        String partName = a.getPartId() != null
                ? catalogReadPort.findPartSummary(a.getPartId()).map(CatalogReadPort.PartSummary::name).orElse(null)
                : null;
        String soRef = a.getSalesOrderId() != null
                ? salesOrderRepository.findById(a.getSalesOrderId()).map(so -> so.getReference()).orElse(null)
                : null;
        return toView(a, customerName, partName, soRef);
    }

    private Map<UUID, String> loadSalesOrderRefs(Set<UUID> soIds) {
        Map<UUID, String> refs = new java.util.HashMap<>();
        salesOrderRepository.findAllById(soIds).forEach(so -> refs.put(so.getId(), so.getReference()));
        return refs;
    }

    private ZoneId resolveZone(String tz) {
        if (tz != null && !tz.isBlank()) {
            try {
                return ZoneId.of(tz.trim());
            } catch (Exception ignored) {
                // Fallback to tenant timezone
            }
        }
        return tenantReadPort.findById(TenantContext.require())
                .map(TenantReadPort.TenantSummary::timezone)
                .map(zoneStr -> {
                    try {
                        return ZoneId.of(zoneStr);
                    } catch (Exception ignored) {
                        return ZoneId.of("UTC");
                    }
                })
                .orElse(ZoneId.of("UTC"));
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static AppointmentView toView(Appointment a, String customerName, String partName, String soRef) {
        return new AppointmentView(
                a.getId(),
                a.getReference(),
                a.getCustomerId(),
                customerName,
                a.getGuestName(),
                a.getGuestPhone(),
                a.getServiceTitle(),
                a.getPartId(),
                partName,
                a.getSalesOrderId(),
                soRef,
                a.getScheduledAt(),
                a.getDurationMins(),
                a.getAssignedLead(),
                a.getLocation(),
                a.getStatus(),
                a.getArrivedAt(),
                a.getCompletedAt(),
                a.getNotes(),
                a.getCreatedAt(),
                a.getUpdatedAt()
        );
    }

    private static AppointmentSnapshot toSnapshot(Appointment a, String customerName) {
        return new AppointmentSnapshot(
                a.getId(),
                a.getReference(),
                a.getCustomerId(),
                customerName,
                a.getGuestName(),
                a.getGuestPhone(),
                a.getServiceTitle(),
                a.getPartId(),
                a.getSalesOrderId(),
                a.getScheduledAt(),
                a.getDurationMins(),
                a.getAssignedLead(),
                a.getLocation(),
                a.getStatus(),
                a.getArrivedAt(),
                a.getCompletedAt(),
                a.getNotes()
        );
    }
}
