package com.ims.architecture;

import com.ims.common.audit.AuditEntry;
import com.ims.common.audit.AuditEvent;
import com.ims.common.audit.AuditEventRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.platform.PlatformAuditEntry;
import com.ims.platform.PlatformAuditLog;
import com.ims.platform.PlatformAuditLogRepository;
import com.ims.platform.PlatformAuditRecorder;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.hibernate.annotations.Immutable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.CrudRepository;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Enforces rigid audit trail invariants:
 * 1. Legacy Hibernate @Audited / AuditEventListener / AuditService must not exist.
 * 2. AuditEvent and PlatformAuditLog must be @Immutable with zero public constructors or setters.
 * 3. AuditEventRepository and PlatformAuditLogRepository must not expose delete/update/saveAll methods.
 * 4. Only AuditRecorder may call AuditEventRepository.save, and only PlatformAuditRecorder may call PlatformAuditLogRepository.save.
 * 5. AuditEntry and PlatformAuditEntry constructors must be package-private.
 */
class AuditRulesTest {

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.ims");
    }

    @Test
    void legacyHibernateAuditClassesMustNotExist() {
        Set<String> forbiddenNames = Set.of(
                "com.ims.common.audit.Audited",
                "com.ims.common.audit.AuditIgnore",
                "com.ims.common.audit.AuditEventListener",
                "com.ims.common.audit.AuditHibernateIntegrator",
                "com.ims.common.audit.AuditService"
        );
        for (JavaClass jc : classes) {
            assertThat(forbiddenNames)
                    .as("Legacy audit class %s must be retired", jc.getName())
                    .doesNotContain(jc.getName());
        }
    }

    @Test
    void auditEntitiesMustBeImmutableAndHaveNoSetters() {
        for (Class<?> entityClass : Set.of(AuditEvent.class, PlatformAuditLog.class)) {
            assertThat(entityClass.isAnnotationPresent(Immutable.class))
                    .as("%s must carry @Immutable", entityClass.getSimpleName())
                    .isTrue();

            for (Constructor<?> ctor : entityClass.getDeclaredConstructors()) {
                assertThat(Modifier.isPublic(ctor.getModifiers()))
                        .as("%s must not have public constructors", entityClass.getSimpleName())
                        .isFalse();
            }

            for (Method m : entityClass.getDeclaredMethods()) {
                assertThat(m.getName())
                        .as("%s must not declare setter %s", entityClass.getSimpleName(), m.getName())
                        .doesNotStartWith("set");
            }
        }
    }

    @Test
    void auditRepositoriesMustForbidMutatingMethods() {
        Set<String> forbiddenPrefixes = Set.of("delete", "remove", "update", "saveAll");
        for (Class<?> repoClass : Set.of(AuditEventRepository.class, PlatformAuditLogRepository.class)) {
            assertThat(JpaRepository.class.isAssignableFrom(repoClass)).isFalse();
            assertThat(CrudRepository.class.isAssignableFrom(repoClass)).isFalse();

            for (Method m : repoClass.getDeclaredMethods()) {
                for (String prefix : forbiddenPrefixes) {
                    assertThat(m.getName())
                            .as("%s must not declare mutating/deleting method: %s", repoClass.getSimpleName(), m.getName())
                            .doesNotStartWith(prefix);
                }
            }
        }
    }

    @Test
    void onlyAuditRecordersMayPersistAuditEntities() {
        noClasses()
                .that().doNotHaveFullyQualifiedName(AuditRecorder.class.getName())
                .should().callMethod(AuditEventRepository.class, "save", AuditEvent.class)
                .allowEmptyShould(true)
                .check(classes);

        noClasses()
                .that().doNotHaveFullyQualifiedName(PlatformAuditRecorder.class.getName())
                .should().callMethod(PlatformAuditLogRepository.class, "save", PlatformAuditLog.class)
                .allowEmptyShould(true)
                .check(classes);
    }

    @Test
    void auditEntriesCannotBeConstructedOutsideTheirPackage() {
        for (Class<?> entryClass : Set.of(AuditEntry.class, PlatformAuditEntry.class)) {
            for (Constructor<?> ctor : entryClass.getDeclaredConstructors()) {
                assertThat(Modifier.isPublic(ctor.getModifiers())).isFalse();
                assertThat(Modifier.isProtected(ctor.getModifiers())).isFalse();
            }
        }
        JavaClass auditEntryClass = classes.get(AuditEntry.class);
        auditEntryClass.getConstructors().forEach(c ->
                assertThat(c.getModifiers()).doesNotContain(JavaModifier.PUBLIC)
        );
    }
}
