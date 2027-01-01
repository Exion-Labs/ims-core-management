package com.ims.common.maintenance;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Lets a tenant API handler run while maintenance is active. Every other handler is rejected.
 * The list of annotated handlers is checked by MaintenanceRulesTest.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AllowedDuringMaintenance {

    String reason();
}
