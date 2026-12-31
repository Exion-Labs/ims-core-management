package com.ims.accounting.spi;

import java.time.LocalDate;
import java.util.List;

/** Tells the reports which sales are missing a cost, because profit is overstated until the cost is entered. */
public interface SoldGoodsPort {

    /** References of the orders with goods shipped between the dates whose cost is still unknown. */
    List<String> findOrdersWithoutCost(LocalDate from, LocalDate to);
}
