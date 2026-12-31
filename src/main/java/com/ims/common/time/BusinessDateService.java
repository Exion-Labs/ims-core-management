package com.ims.common.time;

import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantReadPort;
import com.ims.shared.exception.ValidationException;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * Single source of the business date. The date is taken in the tenant time zone, not the server time zone,
 * and dates entered by users are rejected when they are in the future.
 */
@Component
public class BusinessDateService {

    private final TenantReadPort tenantReadPort;

    public BusinessDateService(TenantReadPort tenantReadPort) {
        this.tenantReadPort = tenantReadPort;
    }

    public LocalDate today() {
        return LocalDate.now(zone());
    }

    /** Returns the requested date, or today when none is given. */
    public LocalDate resolveDate(LocalDate requested, String fieldName) {
        LocalDate today = today();
        if (requested == null) {
            return today;
        }
        if (requested.isAfter(today)) {
            throw futureDate(fieldName, requested, today);
        }
        return requested;
    }

    /** Returns the requested time, or now when none is given. A time later today is accepted. */
    public Instant resolveInstant(Instant requested, String fieldName) {
        if (requested == null) {
            return Instant.now();
        }
        ZoneId zone = zone();
        LocalDate today = LocalDate.now(zone);
        LocalDate date = requested.atZone(zone).toLocalDate();
        if (date.isAfter(today)) {
            throw futureDate(fieldName, date, today);
        }
        return requested;
    }

    public LocalDate toDate(Instant instant) {
        return instant.atZone(zone()).toLocalDate();
    }

    /** The moment at which the date begins in the tenant time zone. */
    public Instant startOf(LocalDate date) {
        return date.atStartOfDay(zone()).toInstant();
    }

    private static ValidationException futureDate(String fieldName, LocalDate requested, LocalDate today) {
        return new ValidationException(fieldName + " (" + requested + ") cannot be later than today (" + today + ")");
    }

    private ZoneId zone() {
        return tenantReadPort.findById(TenantContext.require())
                .map(TenantReadPort.TenantSummary::timezone)
                .map(BusinessDateService::parseZone)
                .orElse(ZoneOffset.UTC);
    }

    private static ZoneId parseZone(String timezone) {
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }
}
