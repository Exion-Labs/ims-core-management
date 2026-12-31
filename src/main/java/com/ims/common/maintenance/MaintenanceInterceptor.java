package com.ims.common.maintenance;

import com.ims.config.tenant.TenantContext;
import com.ims.shared.exception.MaintenanceModeException;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

/**
 * Rejects tenant API requests while maintenance is active. It runs before the controller and the
 * idempotency aspect, so a rejected request changes nothing and does not use its idempotency key.
 */
@Component
public class MaintenanceInterceptor implements HandlerInterceptor {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final String COUNTED = MaintenanceInterceptor.class.getName() + ".counted";

    private final MaintenanceState state;

    public MaintenanceInterceptor(MaintenanceState state) {
        this.state = state;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() != DispatcherType.REQUEST || isAllowedHandler(handler)) {
            return true;
        }
        boolean write = !SAFE_METHODS.contains(request.getMethod());
        // Count before checking, so that a write accepted just before the lock is always visible.
        if (write) {
            state.writeStarted();
        }
        if (state.blocks(TenantContext.current().orElse(null))) {
            if (write) {
                state.writeFinished();
            }
            throw new MaintenanceModeException(state.retryAfterSeconds());
        }
        if (write) {
            request.setAttribute(COUNTED, Boolean.TRUE);
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (request.getAttribute(COUNTED) != null) {
            request.removeAttribute(COUNTED);
            state.writeFinished();
        }
    }

    private static boolean isAllowedHandler(Object handler) {
        return handler instanceof HandlerMethod method
                && method.hasMethodAnnotation(AllowedDuringMaintenance.class);
    }
}
