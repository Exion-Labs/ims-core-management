package com.ims.shared;

import java.math.BigDecimal;
import java.util.UUID;

/** A total for one record, as returned by a grouped query. */
public record AmountById(UUID id, BigDecimal amount) {
}
