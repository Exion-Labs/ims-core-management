package com.ims.fulfillment.domain.model;

import com.ims.common.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** One booked service on an appointment, holding a snapshot of its name, time and price. */
@Entity
@Table(name = "appointment_services")
public class AppointmentServiceItem extends BaseTenantEntity {

    @Column(name = "appointment_id", nullable = false)
    private UUID appointmentId;

    @Column(name = "part_id", nullable = false)
    private UUID partId;

    @Column(name = "service_name", nullable = false, length = 200)
    private String serviceName;

    @Column(name = "duration_mins", nullable = false)
    private int durationMins;

    @Column(name = "buffer_mins", nullable = false)
    private int bufferMins;

    /** Null means the price is decided at checkout. */
    @Column(name = "unit_price", precision = 19, scale = 6)
    private BigDecimal unitPrice;

    @Column(name = "position", nullable = false)
    private int sortOrder;

    public UUID getAppointmentId() { return appointmentId; }
    public void setAppointmentId(UUID appointmentId) { this.appointmentId = appointmentId; }

    public UUID getPartId() { return partId; }
    public void setPartId(UUID partId) { this.partId = partId; }

    public String getServiceName() { return serviceName; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }

    public int getDurationMins() { return durationMins; }
    public void setDurationMins(int durationMins) { this.durationMins = durationMins; }

    public int getBufferMins() { return bufferMins; }
    public void setBufferMins(int bufferMins) { this.bufferMins = bufferMins; }

    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }

    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int sortOrder) { this.sortOrder = sortOrder; }
}
