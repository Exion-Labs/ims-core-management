package com.ims.catalog.application;

import com.ims.catalog.domain.model.BomItem;
import com.ims.catalog.domain.model.BomItemSubstitute;
import com.ims.catalog.domain.model.Part;
import com.ims.catalog.infrastructure.persistence.BomItemRepository;
import com.ims.catalog.infrastructure.persistence.BomItemSubstituteRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BomServiceTest {

    @Mock
    private BomItemRepository bomItemRepository;

    @Mock
    private BomItemSubstituteRepository substituteRepository;

    @Mock
    private PartService partService;

    @Mock
    private AuditRecorder auditRecorder;

    @InjectMocks
    private BomService service;

    @Test
    void addDeleteAndSubstituteBomItemsEnforcesRules() {
        UUID assemblyId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        Part nonAssembly = new Part();
        nonAssembly.setId(assemblyId);
        nonAssembly.setIpn("R-1");
        nonAssembly.setAssembly(false);

        when(partService.requirePart(assemblyId)).thenReturn(nonAssembly);
        assertThatThrownBy(() -> service.addBomItem(assemblyId,
                new BomService.AddBomItemCommand(subId, BigDecimal.ONE, "R1", false, false, true, false, null)))
                .isInstanceOf(BusinessRuleException.class);

        Part assembly = new Part();
        assembly.setId(assemblyId);
        assembly.setIpn("ASM-1");
        assembly.setAssembly(true);
        Part sub = new Part();
        sub.setId(subId);
        sub.setIpn("SUB-1");
        sub.setName("Cap");
        sub.setUnit("pcs");

        when(partService.requirePart(assemblyId)).thenReturn(assembly);
        when(partService.requirePart(subId)).thenReturn(sub);

        assertThatThrownBy(() -> service.addBomItem(assemblyId,
                new BomService.AddBomItemCommand(subId, BigDecimal.ZERO, "C1", false, false, true, false, null)))
                .isInstanceOf(ValidationException.class);

        when(bomItemRepository.existsByPartIdAndSubPartId(assemblyId, subId)).thenReturn(true);
        assertThatThrownBy(() -> service.addBomItem(assemblyId,
                new BomService.AddBomItemCommand(subId, BigDecimal.TWO, "C1", false, false, true, false, null)))
                .isInstanceOf(ConflictException.class);

        when(bomItemRepository.existsByPartIdAndSubPartId(assemblyId, subId)).thenReturn(false);
        when(bomItemRepository.saveAndFlush(any(BomItem.class))).thenAnswer(inv -> {
            BomItem bi = inv.getArgument(0);
            bi.setId(UUID.randomUUID());
            return bi;
        });

        BomService.BomItemView added = service.addBomItem(assemblyId,
                new BomService.AddBomItemCommand(subId, BigDecimal.TWO, "C1", false, false, true, false, "ok"));
        assertThat(added.quantity()).isEqualByComparingTo("2");
        verify(auditRecorder).record(any());

        // List BOM items
        BomItem item = new BomItem();
        item.setId(added.id());
        item.setPartId(assemblyId);
        item.setSubPartId(subId);
        item.setQuantity(BigDecimal.TWO);
        when(bomItemRepository.findByPartIdOrderByCreatedAtAsc(assemblyId, PageRequest.of(0, 10)))
                .thenReturn(new PageImpl<>(List.of(item)));
        when(substituteRepository.findByBomItemIdInOrderByCreatedAtAsc(List.of(added.id()))).thenReturn(List.of());
        when(partService.findPartsByIds(any())).thenReturn(List.of(sub));

        Page<BomService.BomItemView> page = service.listBomItems(assemblyId, PageRequest.of(0, 10));
        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().getFirst().subPartIpn()).isEqualTo("SUB-1");

        // Add substitute & delete
        UUID altId = UUID.randomUUID();
        Part alt = new Part();
        alt.setId(altId);
        alt.setIpn("ALT-1");
        alt.setName("Alt Cap");
        when(bomItemRepository.findById(added.id())).thenReturn(Optional.of(item));
        when(partService.requirePart(altId)).thenReturn(alt);
        when(substituteRepository.existsByBomItemIdAndPartId(added.id(), altId)).thenReturn(false);
        when(substituteRepository.saveAndFlush(any(BomItemSubstitute.class))).thenAnswer(inv -> {
            BomItemSubstitute s = inv.getArgument(0);
            s.setId(UUID.randomUUID());
            return s;
        });
        assertThat(service.addSubstitute(added.id(), altId).partIpn()).isEqualTo("ALT-1");

        service.deleteBomItem(added.id());
        verify(bomItemRepository).delete(item);
    }
}
