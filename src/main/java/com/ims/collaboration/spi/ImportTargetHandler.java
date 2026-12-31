package com.ims.collaboration.spi;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SPI implemented by domain modules to validate and commit tabular import rows for a target entity type.
 */
public interface ImportTargetHandler {

    boolean supports(String targetType);

    /** Permissions the user must hold, matching those of the screens that make the same changes. */
    Set<String> requiredPermissions();

    default List<ImportModels.RowValidationError> validateRow(Map<String, String> mappedRow) {
        return List.of();
    }

    boolean commitRow(Map<String, String> mappedRow);
}
