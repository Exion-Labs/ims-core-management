package com.ims.fulfillment.domain.model;

import com.ims.common.BaseReturnSettlement;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "return_order_settlements")
public class ReturnOrderSettlement extends BaseReturnSettlement {

    @Column(name = "return_order_id", nullable = false)
    private UUID returnOrderId;

    /** Credit applied automatically to the replacement order of an exchange. */
    public static final String REPLACEMENT_ORDER_CREDIT = "REPLACEMENT_ORDER_CREDIT";

    public ReturnOrderSettlement() {
        super("CASH");
    }

    public UUID getReturnOrderId() {
        return returnOrderId;
    }

    public void setReturnOrderId(UUID returnOrderId) {
        this.returnOrderId = returnOrderId;
    }
}
