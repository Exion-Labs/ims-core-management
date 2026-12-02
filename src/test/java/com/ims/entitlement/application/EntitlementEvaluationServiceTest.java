package com.ims.entitlement.application;

import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.domain.model.Plan;
import com.ims.entitlement.domain.model.PlanFeature;
import com.ims.entitlement.domain.model.TenantFeatureOverride;
import com.ims.entitlement.domain.model.TenantSubscription;
import com.ims.entitlement.infrastructure.persistence.PlanFeatureRepository;
import com.ims.entitlement.infrastructure.persistence.PlanRepository;
import com.ims.entitlement.infrastructure.persistence.TenantFeatureOverrideRepository;
import com.ims.entitlement.infrastructure.persistence.TenantSubscriptionRepository;
import com.ims.entitlement.spi.EntitlementFacade.EffectiveEntitlements;
import com.ims.entitlement.spi.Feature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EntitlementEvaluationServiceTest {

    @Mock
    private PlanRepository planRepository;

    @Mock
    private PlanFeatureRepository planFeatureRepository;

    @Mock
    private TenantSubscriptionRepository subscriptionRepository;

    @Mock
    private TenantFeatureOverrideRepository overrideRepository;

    @InjectMocks
    private EntitlementEvaluationService service;

    @Test
    void computesEffectiveEntitlementsWithOverridesAndEnforcesLimits() {
        UUID tenantId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();

        Plan plan = new Plan();
        plan.setId(planId);
        plan.setCode("PRO");
        plan.setName("Professional");

        TenantSubscription sub = new TenantSubscription();
        sub.setTenantId(tenantId);
        sub.setPlanId(planId);
        sub.setStatus("ACTIVE");

        PlanFeature apiPf = new PlanFeature();
        apiPf.setPlanId(planId);
        apiPf.setFeatureKey(Feature.API_ACCESS.name());
        apiPf.setEnabled(false);

        PlanFeature maxUsersPf = new PlanFeature();
        maxUsersPf.setPlanId(planId);
        maxUsersPf.setFeatureKey(Feature.MAX_USERS.name());
        maxUsersPf.setEnabled(true);
        maxUsersPf.setLimitValue(5L);

        TenantFeatureOverride override = new TenantFeatureOverride();
        override.setTenantId(tenantId);
        override.setFeatureKey(Feature.API_ACCESS.name());
        override.setEnabled(true);
        override.setReason("Trial grant");

        when(subscriptionRepository.findByTenantId(tenantId)).thenReturn(Optional.of(sub));
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(planFeatureRepository.findByPlanId(planId)).thenReturn(List.of(apiPf, maxUsersPf));
        when(overrideRepository.findByTenantId(tenantId)).thenReturn(List.of(override));

        EffectiveEntitlements eff = service.getEffectiveForTenant(tenantId);
        assertThat(eff.planCode()).isEqualTo("PRO");
        assertThat(eff.isEnabled(Feature.API_ACCESS)).isTrue();
        assertThat(eff.getLimit(Feature.MAX_USERS)).isEqualTo(5L);

        TenantContext.runAs(tenantId, () -> {
            service.requireFeature(Feature.API_ACCESS);
            service.requireWithinLimit(Feature.MAX_USERS, 4L);
            assertThatThrownBy(() -> service.requireWithinLimit(Feature.MAX_USERS, 5L))
                    .isInstanceOf(RuntimeException.class);
        });
    }

    @Test
    void assignChangePlanAndOverrideEvictCache() {
        UUID tenantId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        Plan trialPlan = new Plan();
        trialPlan.setId(planId);
        trialPlan.setCode("TRIAL");
        trialPlan.setName("Trial");

        when(planRepository.findByCode(anyString())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            return "TRIAL".equals(code) ? Optional.of(trialPlan) : Optional.empty();
        });
        when(planRepository.save(any(Plan.class))).thenAnswer(inv -> {
            Plan p = inv.getArgument(0);
            if (p.getId() == null) p.setId(UUID.randomUUID());
            return p;
        });

        String assigned = service.assignInitialPlan(tenantId, "UNKNOWN");
        assertThat(assigned).isEqualTo("TRIAL");
        verify(subscriptionRepository).save(any(TenantSubscription.class));

        assertThatThrownBy(() -> service.changeTenantPlan(tenantId, "MISSING"))
                .isInstanceOf(ResourceNotFoundException.class);

        when(subscriptionRepository.findByTenantId(tenantId)).thenReturn(Optional.empty());
        service.changeTenantPlan(tenantId, "TRIAL");
        verify(subscriptionRepository).saveAndFlush(any(TenantSubscription.class));

        when(overrideRepository.findByTenantIdAndFeatureKey(tenantId, Feature.WEBHOOKS.name()))
                .thenReturn(Optional.empty());
        service.setFeatureOverride(tenantId, "webhooks", true, null, null);
        verify(overrideRepository).saveAndFlush(any(TenantFeatureOverride.class));
    }

    @Test
    void listPlansUpdatePlanFeatureAndGetTenantPlanSummaries() {
        UUID planId = UUID.randomUUID();
        Plan plan = new Plan();
        plan.setId(planId);
        plan.setCode("STARTER");
        plan.setName("Starter");
        plan.setDescription("Starter plan");

        when(planRepository.findAll()).thenReturn(List.of(plan));
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(planFeatureRepository.findByPlanId(planId)).thenReturn(List.of());

        assertThat(service.listPlans()).hasSize(1);

        // Core feature cannot be disabled
        assertThatThrownBy(() -> service.updatePlanFeature(planId, Feature.PARTS.name(), false, null))
                .isInstanceOf(BusinessRuleException.class);

        UUID t1 = UUID.randomUUID();
        TenantSubscription sub = new TenantSubscription();
        sub.setTenantId(t1);
        sub.setPlanId(planId);
        when(subscriptionRepository.findByTenantIdIn(List.of(t1))).thenReturn(List.of(sub));
        Map<UUID, EntitlementEvaluationService.TenantPlanSummary> summaries =
                service.getTenantPlanSummaries(List.of(t1));
        assertThat(summaries).containsKey(t1);
        assertThat(summaries.get(t1).planCode()).isEqualTo("STARTER");
    }
}
