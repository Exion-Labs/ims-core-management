package com.ims.catalog.application;

import com.ims.catalog.domain.model.Part;
import com.ims.catalog.domain.model.PartCategory;
import com.ims.catalog.domain.service.PartParameterValidator;
import com.ims.catalog.infrastructure.persistence.ParameterTemplateRepository;
import com.ims.catalog.infrastructure.persistence.PartCategoryRepository;
import com.ims.catalog.infrastructure.persistence.PartParameterRepository;
import com.ims.catalog.infrastructure.persistence.PartRepository;
import com.ims.collaboration.spi.TabularExportPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxWriter;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PartServiceTest {

    @Mock private PartRepository partRepository;
    @Mock private PartCategoryRepository categoryRepository;
    @Mock private PartCategoryService categoryService;
    @Mock private ParameterTemplateRepository templateRepository;
    @Mock private PartParameterRepository parameterRepository;
    @Mock private PartParameterValidator parameterValidator;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private OutboxWriter outboxWriter;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private TabularExportPort tabularExportPort;
    @Mock private AuditRecorder auditRecorder;

    private PartService service;

    @BeforeEach
    void setUp() {
        service = new PartService(
                partRepository, categoryRepository, categoryService, templateRepository,
                parameterRepository, parameterValidator, entitlementFacade, outboxWriter,
                eventPublisher, tabularExportPort, auditRecorder
        );
    }

    @Test
    void createPartValidatesRulesAndPersistsPart() {
        when(partRepository.count()).thenReturn(5L);

        assertThatThrownBy(() -> service.createPart(new PartService.CreatePartCommand(
                " ", "Res", null, null, null, null, null, null, null,
                true, false, false, true, false, true, false, false, null, null
        ))).isInstanceOf(ValidationException.class);

        assertThatThrownBy(() -> service.createPart(new PartService.CreatePartCommand(
                "R-1", " ", null, null, null, null, null, null, null,
                true, false, false, true, false, true, false, false, null, null
        ))).isInstanceOf(ValidationException.class);

        assertThatThrownBy(() -> service.createPart(new PartService.CreatePartCommand(
                "V-1", "Virtual", null, null, null, null, null, null, null,
                true, false, false, true, false, true, false, true, null, null
        ))).isInstanceOf(BusinessRuleException.class);

        UUID structCatId = UUID.randomUUID();
        PartCategory structCat = new PartCategory();
        structCat.setId(structCatId);
        structCat.setName("Top");
        structCat.setStructural(true);
        when(categoryService.requireCategory(structCatId)).thenReturn(structCat);

        assertThatThrownBy(() -> service.createPart(new PartService.CreatePartCommand(
                "R-1", "Res", null, structCatId, null, null, null, null, null,
                true, false, false, true, false, true, false, false, null, null
        ))).isInstanceOf(BusinessRuleException.class);

        when(partRepository.existsByIpnAndRevision("R-1", "A")).thenReturn(true);
        assertThatThrownBy(() -> service.createPart(new PartService.CreatePartCommand(
                "R-1", "Res", null, null, "A", null, null, null, null,
                true, false, false, true, false, true, false, false, null, null
        ))).isInstanceOf(ConflictException.class);

        UUID catId = UUID.randomUUID();
        PartCategory cat = new PartCategory();
        cat.setId(catId);
        cat.setName("Resistors");
        cat.setPathString("Components / Resistors");
        cat.setStructural(false);
        when(categoryService.requireCategory(catId)).thenReturn(cat);
        when(categoryRepository.findById(catId)).thenReturn(Optional.of(cat));
        when(partRepository.existsByIpnAndRevision("R-2", "A")).thenReturn(false);
        when(partRepository.saveAndFlush(any(Part.class))).thenAnswer(inv -> {
            Part p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            p.setCreatedAt(Instant.now());
            p.setUpdatedAt(Instant.now());
            return p;
        });
        when(parameterRepository.findByPartIdOrderByCreatedAtAsc(any())).thenReturn(List.of());

        PartService.PartView created = TenantContext.callUncheckedAs(UUID.randomUUID(), () -> service.createPart(new PartService.CreatePartCommand(
                "R-2", "10k Resistor", "0603", catId, "A", null, null, "pcs", new BigDecimal("100"),
                true, false, false, true, false, true, false, false, Map.of("tol", "1%"), null
        )));

        verify(entitlementFacade, atLeastOnce()).requireWithinLimit(Feature.MAX_PARTS, 5L);
        verify(auditRecorder).record(any());
        assertThat(created.ipn()).isEqualTo("R-2");
        assertThat(created.categoryName()).isEqualTo("Resistors");
    }

    @Test
    void getUpdateAndDeletePartEnforceLockAndPersistChanges() {
        UUID partId = UUID.randomUUID();
        when(partRepository.findById(partId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getPart(partId)).isInstanceOf(ResourceNotFoundException.class);

        Part part = new Part();
        part.setId(partId);
        part.setIpn("R-10");
        part.setName("Old Name");
        part.setRevision("A");
        part.setLocked(true);
        part.setActive(true);
        part.setComponent(true);
        part.setPurchaseable(true);
        when(partRepository.findById(partId)).thenReturn(Optional.of(part));
        when(partRepository.saveAndFlush(any(Part.class))).thenAnswer(inv -> inv.getArgument(0));
        when(parameterRepository.findByPartIdOrderByCreatedAtAsc(partId)).thenReturn(List.of());

        assertThatThrownBy(() -> service.updatePart(partId, new PartService.UpdatePartCommand(
                null, "New Name", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null
        ))).isInstanceOf(ConflictException.class);

        // Unlock and update
        PartService.PartView unlocked = service.updatePart(partId, new PartService.UpdatePartCommand(
                null, null, null, null, null, null, null, null, null,
                null, false, null, null, null, null, null, null, null
        ));
        assertThat(unlocked.locked()).isFalse();

        part.setLocked(false);
        PartService.PartView updated = service.updatePart(partId, new PartService.UpdatePartCommand(
                null, "New Name", "Desc", null, null, null, null, "ea", new BigDecimal("50"),
                true, null, false, true, false, true, true, false, Map.of("k", "v")
        ));
        assertThat(updated.name()).isEqualTo("New Name");
        assertThat(updated.unit()).isEqualTo("ea");

        service.deletePart(partId);
        verify(partRepository).delete(part);
    }
}
