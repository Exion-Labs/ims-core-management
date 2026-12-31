package com.ims.fulfillment.api;

import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.fulfillment.application.AppointmentCheckoutService;
import com.ims.fulfillment.application.AppointmentService;
import com.ims.shared.PaginationUtils;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/appointments")
@RequiresFeature(Feature.APPOINTMENTS)
public class AppointmentController {

    private final AppointmentService appointmentService;
    private final AppointmentCheckoutService checkoutService;

    public AppointmentController(AppointmentService appointmentService, AppointmentCheckoutService checkoutService) {
        this.appointmentService = appointmentService;
        this.checkoutService = checkoutService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public Page<AppointmentService.AppointmentView> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean includeCancelled,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        Pageable basePageable = PaginationUtils.pageable(
                page,
                size,
                200,
                sort,
                Map.of(
                        "reference", "reference",
                        "serviceTitle", "serviceTitle",
                        "scheduledAt", "scheduledAt",
                        "status", "status",
                        "assignedLead", "assignedLead",
                        "location", "location",
                        "createdAt", "createdAt"
                ),
                Sort.by(Sort.Direction.ASC, "scheduledAt")
                        .and(Sort.by(Sort.Direction.ASC, "reference"))
                        .and(Sort.by(Sort.Direction.ASC, "id"))
        );
        Sort stableSort = basePageable.getSort()
                .and(Sort.by(Sort.Direction.ASC, "reference"))
                .and(Sort.by(Sort.Direction.ASC, "id"));
        Pageable stablePageable = PageRequest.of(basePageable.getPageNumber(), basePageable.getPageSize(), stableSort);
        return appointmentService.searchAppointments(
                q,
                status,
                customerId,
                from,
                to,
                includeCancelled,
                stablePageable
        );
    }

    @GetMapping("/calendar-dots")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public AppointmentService.AppointmentCalendarDotsResponse calendarDots(
            @RequestParam Instant from,
            @RequestParam Instant to,
            @RequestParam(required = false) String tz
    ) {
        return appointmentService.getCalendarDots(from, to, tz);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public AppointmentService.AppointmentView get(@PathVariable UUID id) {
        return appointmentService.getAppointment(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:CREATE')")
    public AppointmentService.AppointmentView create(@Valid @RequestBody AppointmentService.CreateAppointmentCommand cmd) {
        return appointmentService.createAppointment(cmd);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public AppointmentService.AppointmentView update(
            @PathVariable UUID id,
            @Valid @RequestBody AppointmentService.UpdateAppointmentCommand cmd
    ) {
        return appointmentService.updateAppointment(id, cmd);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public AppointmentService.AppointmentView updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody AppointmentService.UpdateAppointmentStatusCommand cmd
    ) {
        return appointmentService.updateStatus(id, cmd);
    }

    @PostMapping("/{id}/checkout")
    @PreAuthorize("hasAuthority('ORDER:CREATE') and hasAuthority('ORDER:UPDATE')"
            + " and (!#cmd.saveAsClient() or hasAuthority('COMPANY:CREATE'))")
    public AppointmentCheckoutService.CheckoutResult checkout(
            @PathVariable UUID id,
            @Valid @RequestBody AppointmentCheckoutService.CheckoutCommand cmd
    ) {
        return checkoutService.checkout(id, cmd);
    }

    @PostMapping("/{id}/reopen")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public AppointmentService.AppointmentView reopen(
            @PathVariable UUID id,
            @Valid @RequestBody AppointmentService.ReopenAppointmentCommand cmd
    ) {
        return appointmentService.reopenAppointment(id, cmd);
    }
}
