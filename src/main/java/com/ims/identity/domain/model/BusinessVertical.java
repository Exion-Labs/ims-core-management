package com.ims.identity.domain.model;

import java.util.Locale;

/**
 * Supported business verticals used to seed default dashboard blueprints,
 * feature overrides, and UI terminology during tenant provisioning.
 */
public enum BusinessVertical {
    TRADE_SPAREPARTS,
    SALON,
    FLOWER_DECOR;

    public static BusinessVertical fromString(String value) {
        if (value == null || value.isBlank()) {
            return TRADE_SPAREPARTS;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (BusinessVertical v : values()) {
            if (v.name().equals(normalized)) {
                return v;
            }
        }
        return TRADE_SPAREPARTS;
    }
}
