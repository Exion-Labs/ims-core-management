package com.ims.catalog.application;

import com.ims.catalog.domain.model.PartCategory;
import com.ims.catalog.infrastructure.persistence.PartCategoryRepository;
import com.ims.catalog.infrastructure.persistence.PartRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PartCategoryServiceTest {

    @Mock
    private PartCategoryRepository categoryRepository;

    @Mock
    private PartRepository partRepository;

    @Mock
    private AuditRecorder auditRecorder;

    @InjectMocks
    private PartCategoryService service;

    @Test
    void createAndListCategoriesBuildsPathsAndCounts() {
        assertThatThrownBy(() -> service.createCategory(new PartCategoryService.CreateCategoryCommand(" ", null, null, false, null, null)))
                .isInstanceOf(ValidationException.class);

        UUID parentId = UUID.randomUUID();
        PartCategory parent = new PartCategory();
        parent.setId(parentId);
        parent.setName("Electronics");
        parent.setPath("p1");
        parent.setPathString("Electronics");

        when(categoryRepository.findById(parentId)).thenReturn(Optional.of(parent));
        when(categoryRepository.save(any(PartCategory.class))).thenAnswer(inv -> inv.getArgument(0));

        PartCategoryService.CategoryView created = service.createCategory(
                new PartCategoryService.CreateCategoryCommand("Resistors", "SMD", parentId, false, null, "cpu")
        );
        assertThat(created.pathString()).isEqualTo("Electronics / Resistors");
        verify(auditRecorder).record(any());

        when(categoryRepository.findAllByOrderByPathStringAsc()).thenReturn(List.of(parent));
        when(partRepository.countPartsGroupedByCategory()).thenReturn(List.<Object[]>of(new Object[]{parentId, 4L}));
        List<PartCategoryService.CategoryView> list = service.listCategories();
        assertThat(list).hasSize(1);
        assertThat(list.getFirst().directPartCount()).isEqualTo(4L);
    }

    @Test
    void updateAndMoveSubtreeValidatesStructuralAndCycles() {
        UUID catId = UUID.randomUUID();
        PartCategory cat = new PartCategory();
        cat.setId(catId);
        cat.setName("Resistors");
        cat.setPath("root.child");
        cat.setPathString("Electronics / Resistors");
        cat.setStructural(false);

        when(categoryRepository.findById(catId)).thenReturn(Optional.of(cat));
        when(partRepository.existsByCategoryId(catId)).thenReturn(true);

        assertThatThrownBy(() -> service.updateCategory(catId, new PartCategoryService.UpdateCategoryCommand(null, null, true, null, null)))
                .isInstanceOf(BusinessRuleException.class);

        assertThatThrownBy(() -> service.moveSubtree(catId, catId))
                .isInstanceOf(ValidationException.class);

        UUID descId = UUID.randomUUID();
        PartCategory desc = new PartCategory();
        desc.setId(descId);
        desc.setPath("root.child.grandchild");
        when(categoryRepository.findById(descId)).thenReturn(Optional.of(desc));

        assertThatThrownBy(() -> service.moveSubtree(catId, descId))
                .isInstanceOf(ValidationException.class);
    }
}
