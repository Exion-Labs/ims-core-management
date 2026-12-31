package com.ims.common.maintenance;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class MaintenanceJobPauseAspect {

    private final MaintenanceState state;

    public MaintenanceJobPauseAspect(MaintenanceState state) {
        this.state = state;
    }

    @Around("@annotation(com.ims.common.maintenance.PausedDuringMaintenance)")
    public Object pause(ProceedingJoinPoint pjp) throws Throwable {
        return state.isActive() ? null : pjp.proceed();
    }
}
