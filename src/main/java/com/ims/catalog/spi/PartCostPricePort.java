package com.ims.catalog.spi;

import java.math.BigDecimal;
import java.util.UUID;

/** Lets the stock module record what a part cost when the catalog has no cost price. */
public interface PartCostPricePort {

    /**
     * Saves the cost price, in the base currency, of a part that has none.
     * Nothing changes if the part already has a cost price, is locked, or is priced in another currency.
     *
     * @return true if the cost price was saved
     */
    boolean fillMissingCostPrice(UUID partId, BigDecimal costPrice);
}
