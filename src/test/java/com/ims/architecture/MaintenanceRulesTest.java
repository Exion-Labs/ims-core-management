package com.ims.architecture;

import com.ims.common.maintenance.AllowedDuringMaintenance;
import com.ims.common.maintenance.PausedDuringMaintenance;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the maintenance lock complete. Changing either list below is a deliberate decision:
 * it lets a request or a job write to the database while a release is in progress.
 */
class MaintenanceRulesTest {

    private static final Set<String> ALLOWED_HANDLERS = Set.of(
            "AuthController.signIn",
            "AuthController.rotate",
            "AuthController.signOut",
            "SystemStatusController.status");

    /** Scheduled methods that keep running because they do not write to the database. */
    private static final Set<String> RUNNING_JOBS = Set.of(
            "MaintenanceState.refreshPeriodically",
            "NotificationSseHub.sendHeartbeatsAndSweepTickets",
            "SseService.purgeExpiredTickets");

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.ims");
    }

    @Test
    void onlyApprovedHandlersRunDuringMaintenance() {
        Set<String> annotated = classes.stream()
                .flatMap(c -> c.getMethods().stream())
                .filter(m -> m.isAnnotatedWith(AllowedDuringMaintenance.class))
                .map(MaintenanceRulesTest::name)
                .collect(Collectors.toSet());

        assertThat(annotated).isEqualTo(ALLOWED_HANDLERS);
    }

    @Test
    void everyScheduledJobPausesDuringMaintenanceOrIsListed() {
        for (JavaClass javaClass : classes) {
            for (JavaMethod method : javaClass.getMethods()) {
                if (method.isAnnotatedWith(Scheduled.class) && !RUNNING_JOBS.contains(name(method))) {
                    assertThat(method.isAnnotatedWith(PausedDuringMaintenance.class))
                            .as("%s must use @PausedDuringMaintenance", method.getFullName())
                            .isTrue();
                }
            }
        }
    }

    private static String name(JavaMethod method) {
        return method.getOwner().getSimpleName() + "." + method.getName();
    }
}
