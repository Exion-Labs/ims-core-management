package com.ims.fulfillment.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.FulfillmentAuditEntry;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.AppointmentServiceSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.AppointmentSnapshot;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.FeatureNotEnabledException;
import com.ims.fulfillment.domain.model.Appointment;
import com.ims.fulfillment.domain.model.AppointmentServiceItem;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.infrastructure.persistence.AppointmentRepository;
import com.ims.fulfillment.infrastructure.persistence.AppointmentServiceItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.identity.spi.TenantReadPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.InvalidStateTransitionException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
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
import java.util.stream.Collectors;

@Service
public class AppointmentService {

    public record AppointmentServiceView(
            UUID id,
            UUID partId,
            String serviceName,
            int durationMins,
            int bufferMins,
            BigDecimal unitPrice
    ) {}

    /** Omitted values keep the booked snapshot, or come from the catalog when the service is newly added. */
    public record AppointmentServiceInput(
            @NotNull(message = "partId is required") UUID partId,
            @Min(5) @Max(1440) Integer durationMins,
            @Min(0) @Max(240) Integer bufferMins,
            @PositiveOrZero @Digits(integer = 13, fraction = 6) BigDecimal unitPrice
    ) {}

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
            Instant updatedAt,
            List<AppointmentServiceView> services,
            boolean billed
    ) {}

    public record AppointmentCalendarDotsResponse(
            List<String> dates,
            int monthTotal
    ) {}

    public record CreateAppointmentCommand(
            UUID customerId,
            @Size(max = 150) String guestName,
            @Size(max = 40) String guestPhone,
            @Size(max = 255) String serviceTitle,
            UUID partId,
            UUID salesOrderId,
            @NotNull Instant scheduledAt,
            @Min(5) @Max(1440) Integer durationMins,
            @Size(max = 150) String assignedLead,
            @Size(max = 150) String location,
            @Size(max = 2000) String notes,
            @Size(max = 20) List<@NotNull @Valid AppointmentServiceInput> services
    ) {}

    /** {@code services}: null leaves the booked services unchanged; a list replaces them. */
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
            @Size(max = 2000) String notes,
            @Size(max = 20) List<@NotNull @Valid AppointmentServiceInput> services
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

    private static final int DEFAULT_DURATION_MINS = 60;
    private static final int MAX_DURATION_MINS = 1440;
    private static final int MAX_TITLE_LENGTH = 255;

    private static final Map<Appointment.Status, Set<Appointment.Status>> ALLOWED_TRANSITIONS = Map.of(
            Appointment.Status.SCHEDULED, Set.of(Appointment.Status.ARRIVED, Appointment.Status.COMPLETED, Appointment.Status.CANCELLED),
            Appointment.Status.ARRIVED, Set.of(Appointment.Status.COMPLETED, Appointment.Status.CANCELLED),
            Appointment.Status.COMPLETED, Set.of(),
            Appointment.Status.CANCELLED, Set.of()
    );

    private final AppointmentRepository appointmentRepository;
    private final AppointmentServiceItemRepository serviceItemRepository;
    private final SalesOrderRepository salesOrderRepository;
    private final PartnerReadPort partnerReadPort;
    private final CatalogReadPort catalogReadPort;
    private final TenantReadPort tenantReadPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditRecorder auditRecorder;
    private final EntitlementFacade entitlementFacade;

    public AppointmentService(
            AppointmentRepository appointmentRepository,
            AppointmentServiceItemRepository serviceItemRepository,
            SalesOrderRepository salesOrderRepository,
            PartnerReadPort partnerReadPort,
            CatalogReadPort catalogReadPort,
            TenantReadPort tenantReadPort,
            ReferenceSequenceService sequenceService,
            AuditRecorder auditRecorder,
            EntitlementFacade entitlementFacade
    ) {
        this.appointmentRepository = appointmentRepository;
        this.serviceItemRepository = serviceItemRepository;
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
            return page.map(a -> toView(a, null, null, null, List.of()));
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
        Map<UUID, SalesOrder> orders = salesOrderRepository.findAllById(soIds).stream()
                .collect(Collectors.toMap(SalesOrder::getId, so -> so));

        Map<UUID, List<AppointmentServiceItem>> services = serviceItemRepository
                .findByAppointmentIdInOrderBySortOrderAsc(content.stream().map(Appointment::getId).toList())
                .stream().collect(Collectors.groupingBy(AppointmentServiceItem::getAppointmentId));

        return page.map(a -> {
            PartnerReadPort.CompanySummary customer = a.getCustomerId() != null ? customers.get(a.getCustomerId()) : null;
            CatalogReadPort.PartSummary part = a.getPartId() != null ? parts.get(a.getPartId()) : null;
            SalesOrder order = a.getSalesOrderId() != null ? orders.get(a.getSalesOrderId()) : null;
            return toView(a, customer != null ? customer.name() : null, part != null ? part.name() : null, order,
                    services.getOrDefault(a.getId(), List.of()));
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
            requireRegistered(customer);
            customerId = customer.id();
            customerName = customer.name();
        } else {
            if (!isWalkInEnabled()) {
                throw new FeatureNotEnabledException(Feature.WALK_IN);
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

        List<AppointmentServiceItem> services = buildServiceItems(cmd.services(), List.of());
        String title = services.isEmpty() ? trimToNull(cmd.serviceTitle()) : summarize(services);
        if (title == null) {
            throw new ValidationException("Select at least one service or enter a service title.");
        }

        Appointment apt = new Appointment();
        apt.setReference(sequenceService.nextReference("APT"));
        apt.setCustomerId(customerId);
        apt.setGuestName(guestName);
        apt.setGuestPhone(guestPhone);
        apt.setServiceTitle(title);
        apt.setPartId(cmd.partId());
        apt.setSalesOrderId(cmd.salesOrderId());
        apt.setScheduledAt(cmd.scheduledAt());
        apt.setDurationMins(cmd.durationMins() != null ? cmd.durationMins()
                : services.isEmpty() ? DEFAULT_DURATION_MINS : totalMinutes(services));
        apt.setAssignedLead(trimToNull(cmd.assignedLead()));
        apt.setLocation(trimToNull(cmd.location()));
        apt.setStatus(Appointment.Status.SCHEDULED.name());
        apt.setNotes(trimToNull(cmd.notes()));

        Appointment saved = appointmentRepository.saveAndFlush(apt);
        saveServiceItems(saved.getId(), services);
        auditRecorder.record(FulfillmentAuditEntry.createAppointment(toSnapshot(saved, customerName, services)));
        return hydrateSingle(saved);
    }

    @Transactional
    public AppointmentView updateAppointment(UUID id, UpdateAppointmentCommand cmd) {
        // Locked because replacing the services does not always change the appointment row itself.
        Appointment apt = appointmentRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found: " + id));
        Appointment.Status currentStatus = parseStatus(apt.getStatus());
        if (currentStatus == Appointment.Status.COMPLETED || currentStatus == Appointment.Status.CANCELLED) {
            throw new InvalidStateTransitionException("Appointment " + apt.getReference(), currentStatus.name(), "EDIT");
        }
        String oldCustomerName = resolveCustomerName(apt.getCustomerId());
        List<AppointmentServiceItem> oldServices = loadServiceItems(id);
        AppointmentSnapshot before = toSnapshot(apt, oldCustomerName, oldServices);
        List<AppointmentServiceItem> services = cmd.services() != null
                ? buildServiceItems(cmd.services(), oldServices)
                : oldServices;

        String customerName = oldCustomerName;
        if (cmd.clearCustomer()) {
            if (!isWalkInEnabled()) {
                throw new FeatureNotEnabledException(Feature.WALK_IN);
            }
            apt.setCustomerId(null);
            customerName = null;
        } else if (cmd.customerId() != null && !cmd.customerId().equals(apt.getCustomerId())) {
            PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(cmd.customerId());
            requireRegistered(customer);
            apt.setCustomerId(customer.id());
            apt.setGuestName(null);
            apt.setGuestPhone(null);
            customerName = customer.name();
        }
        if (cmd.guestName() != null && apt.getCustomerId() == null) {
            if (!isWalkInEnabled()) {
                throw new FeatureNotEnabledException(Feature.WALK_IN);
            }
            apt.setGuestName(trimToNull(cmd.guestName()));
        }
        if (cmd.guestPhone() != null && apt.getCustomerId() == null) {
            apt.setGuestPhone(trimToNull(cmd.guestPhone()));
        }
        if (apt.getCustomerId() == null && (apt.getGuestName() == null || apt.getGuestName().isBlank())) {
            throw new ValidationException("Customer or walk-in guest name is required.");
        }
        applyServiceTitle(apt, cmd, services, oldServices);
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
        } else if (cmd.services() != null && !services.isEmpty()) {
            apt.setDurationMins(totalMinutes(services));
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
        if (cmd.services() != null) {
            serviceItemRepository.deleteAll(oldServices);
            serviceItemRepository.flush();
            saveServiceItems(id, services);
        }
        auditRecorder.record(FulfillmentAuditEntry.editAppointment(before, toSnapshot(saved, customerName, services)));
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
        List<AppointmentServiceItem> services = loadServiceItems(id);
        AppointmentSnapshot before = toSnapshot(apt, customerName, services);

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
                action, before, toSnapshot(saved, customerName, services), trimToNull(cmd.reason())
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
        SalesOrder order = findLinkedOrder(apt);
        if (isBilled(order)) {
            throw new ConflictException("APPOINTMENT_BILLED", "Appointment " + apt.getReference() + " is billed on "
                    + order.getReference() + ". Correct or cancel that bill before reopening the appointment.");
        }
        String reason = trimToNull(cmd.reason());
        if (reason == null) {
            throw new ValidationException("A reason is required to reopen an appointment.");
        }

        String customerName = resolveCustomerName(apt.getCustomerId());
        List<AppointmentServiceItem> services = loadServiceItems(id);
        AppointmentSnapshot before = toSnapshot(apt, customerName, services);

        apt.setStatus(Appointment.Status.SCHEDULED.name());
        apt.setArrivedAt(null);
        apt.setCompletedAt(null);

        Appointment saved = appointmentRepository.save(apt);
        auditRecorder.record(FulfillmentAuditEntry.appointmentAction(
                AuditAction.EDIT, before, toSnapshot(saved, customerName, services), "Reopened: " + reason
        ));
        return hydrateSingle(saved);
    }

    /**
     * Builds the booked services. A service that is already on the booking keeps its snapshot, even when it has
     * since been repriced or deactivated. A newly added one must be an active service that is for sale.
     */
    private List<AppointmentServiceItem> buildServiceItems(
            List<AppointmentServiceInput> inputs,
            List<AppointmentServiceItem> booked
    ) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        List<AppointmentServiceItem> unmatched = new ArrayList<>(booked);
        Map<UUID, CatalogReadPort.ServiceBookingInfo> catalog = catalogReadPort.getServiceBookingInfos(
                inputs.stream().map(AppointmentServiceInput::partId).collect(Collectors.toSet()));

        List<AppointmentServiceItem> items = new ArrayList<>();
        for (AppointmentServiceInput input : inputs) {
            AppointmentServiceItem item = new AppointmentServiceItem();
            AppointmentServiceItem kept = unmatched.stream()
                    .filter(b -> b.getPartId().equals(input.partId())).findFirst().orElse(null);
            if (kept != null) {
                unmatched.remove(kept);
                item.setServiceName(kept.getServiceName());
                item.setDurationMins(kept.getDurationMins());
                item.setBufferMins(kept.getBufferMins());
                item.setUnitPrice(kept.getUnitPrice());
            } else {
                CatalogReadPort.ServiceBookingInfo info = catalog.get(input.partId());
                if (info == null) {
                    throw new ResourceNotFoundException("Service not found: " + input.partId());
                }
                if (!info.service()) {
                    throw new BusinessRuleException("APPOINTMENT_REQUIRES_SERVICE",
                            "'" + info.name() + "' is a product. Only services can be booked in an appointment.");
                }
                if (!info.active() || !info.salable()) {
                    throw new BusinessRuleException("SERVICE_NOT_BOOKABLE",
                            "'" + info.name() + "' is inactive or not for sale, so it cannot be booked.");
                }
                item.setServiceName(info.name());
                item.setDurationMins(info.durationMins() != null ? info.durationMins() : DEFAULT_DURATION_MINS);
                item.setBufferMins(info.bufferMins());
                // Appointment prices are in the base currency. A price in another currency is settled at checkout.
                boolean baseCurrency = info.currency() == null
                        || info.currency().equalsIgnoreCase(tenantReadPort.getCurrentTenantBaseCurrency());
                item.setUnitPrice(baseCurrency ? info.sellingPrice() : null);
            }
            item.setPartId(input.partId());
            if (input.durationMins() != null) item.setDurationMins(input.durationMins());
            if (input.bufferMins() != null) item.setBufferMins(input.bufferMins());
            if (input.unitPrice() != null) item.setUnitPrice(input.unitPrice());
            item.setSortOrder(items.size());
            items.add(item);
        }
        return items;
    }

    private void saveServiceItems(UUID appointmentId, List<AppointmentServiceItem> items) {
        items.forEach(item -> item.setAppointmentId(appointmentId));
        serviceItemRepository.saveAllAndFlush(items);
    }

    private List<AppointmentServiceItem> loadServiceItems(UUID appointmentId) {
        return serviceItemRepository.findByAppointmentIdOrderBySortOrderAsc(appointmentId);
    }

    /** The title is a generated summary while services are booked, and free text otherwise. */
    private static void applyServiceTitle(
            Appointment apt,
            UpdateAppointmentCommand cmd,
            List<AppointmentServiceItem> services,
            List<AppointmentServiceItem> oldServices
    ) {
        if (cmd.services() != null && !services.isEmpty()) {
            apt.setServiceTitle(summarize(services));
            return;
        }
        String title = trimToNull(cmd.serviceTitle());
        if (cmd.serviceTitle() != null && title == null) {
            throw new ValidationException("Service title cannot be blank.");
        }
        if (title == null) {
            if (services.isEmpty() && !oldServices.isEmpty()) {
                throw new ValidationException("Select at least one service or enter a service title.");
            }
            return;
        }
        if (!services.isEmpty() && !title.equals(apt.getServiceTitle())) {
            throw new ValidationException("The title is generated from the booked services. Change the services instead.");
        }
        apt.setServiceTitle(title);
    }

    private static int totalMinutes(List<AppointmentServiceItem> services) {
        int total = services.stream().mapToInt(s -> s.getDurationMins() + s.getBufferMins()).sum();
        if (total > MAX_DURATION_MINS) {
            throw new ValidationException("The booked services exceed " + MAX_DURATION_MINS + " minutes in total.");
        }
        return total;
    }

    /** "Haircut + Facial", shortened to "Haircut + 3 more" when the full list does not fit. */
    private static String summarize(List<AppointmentServiceItem> services) {
        List<String> names = services.stream().map(AppointmentServiceItem::getServiceName).toList();
        String full = String.join(" + ", names);
        for (int shown = names.size() - 1; full.length() > MAX_TITLE_LENGTH && shown > 0; shown--) {
            full = String.join(" + ", names.subList(0, shown)) + " + " + (names.size() - shown) + " more";
        }
        return full;
    }

    /** Locks the appointment so that two staff members cannot bill the same visit. */
    @Transactional
    public Appointment lockForCheckout(UUID id) {
        Appointment apt = appointmentRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found: " + id));
        if (parseStatus(apt.getStatus()) == Appointment.Status.CANCELLED) {
            throw new InvalidStateTransitionException("Appointment " + apt.getReference(), apt.getStatus(), "CHECKOUT");
        }
        SalesOrder order = findLinkedOrder(apt);
        if (isBilled(order)) {
            throw new ConflictException("APPOINTMENT_BILLED",
                    "Appointment " + apt.getReference() + " is already billed on " + order.getReference() + ".");
        }
        return apt;
    }

    @Transactional(readOnly = true)
    public Set<UUID> bookedPartIds(UUID appointmentId) {
        return loadServiceItems(appointmentId).stream()
                .map(AppointmentServiceItem::getPartId).collect(Collectors.toSet());
    }

    /** {@code registeredCustomerId} is null when the bill is on the shared walk-in record. */
    @Transactional
    public AppointmentView completeCheckout(
            Appointment apt, UUID orderId, String orderReference, UUID registeredCustomerId
    ) {
        List<AppointmentServiceItem> services = loadServiceItems(apt.getId());
        AppointmentSnapshot before = toSnapshot(apt, resolveCustomerName(apt.getCustomerId()), services);
        if (apt.getCustomerId() == null && registeredCustomerId != null) {
            apt.setCustomerId(registeredCustomerId);
            apt.setGuestName(null);
            apt.setGuestPhone(null);
        }
        Instant now = Instant.now();
        if (apt.getArrivedAt() == null) apt.setArrivedAt(now);
        if (apt.getCompletedAt() == null) apt.setCompletedAt(now);
        apt.setStatus(Appointment.Status.COMPLETED.name());
        apt.setSalesOrderId(orderId);
        Appointment saved = appointmentRepository.saveAndFlush(apt);
        auditRecorder.record(FulfillmentAuditEntry.appointmentAction(
                AuditAction.CHECKOUT, before,
                toSnapshot(saved, resolveCustomerName(saved.getCustomerId()), services), "Billed on " + orderReference
        ));
        return hydrateSingle(saved);
    }

    private static void requireRegistered(PartnerReadPort.CompanySummary customer) {
        if (customer.walkIn()) {
            throw new ValidationException("Enter the name of the walk-in guest instead of selecting the shared record.");
        }
    }

    private boolean isWalkInEnabled() {
        return entitlementFacade.getEffectiveForCurrentTenant().isEnabled(Feature.WALK_IN);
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
        return toView(a, customerName, partName, findLinkedOrder(a), loadServiceItems(a.getId()));
    }

    private SalesOrder findLinkedOrder(Appointment a) {
        return a.getSalesOrderId() != null ? salesOrderRepository.findById(a.getSalesOrderId()).orElse(null) : null;
    }

    /** A cancelled order no longer counts as a bill, so the visit can be corrected and billed again. */
    private static boolean isBilled(SalesOrder order) {
        return order != null && !"CANCELLED".equals(order.getStatus());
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

    private static AppointmentView toView(
            Appointment a, String customerName, String partName, SalesOrder order, List<AppointmentServiceItem> services
    ) {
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
                order != null ? order.getReference() : null,
                a.getScheduledAt(),
                a.getDurationMins(),
                a.getAssignedLead(),
                a.getLocation(),
                a.getStatus(),
                a.getArrivedAt(),
                a.getCompletedAt(),
                a.getNotes(),
                a.getCreatedAt(),
                a.getUpdatedAt(),
                services.stream().map(s -> new AppointmentServiceView(
                        s.getId(), s.getPartId(), s.getServiceName(),
                        s.getDurationMins(), s.getBufferMins(), s.getUnitPrice()
                )).toList(),
                isBilled(order)
        );
    }

    private static AppointmentSnapshot toSnapshot(
            Appointment a, String customerName, List<AppointmentServiceItem> services
    ) {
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
                a.getNotes(),
                services.stream().map(s -> new AppointmentServiceSnapshot(
                        s.getPartId(), s.getServiceName(), s.getDurationMins(), s.getBufferMins(), s.getUnitPrice()
                )).toList()
        );
    }
}
