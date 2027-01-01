package com.ims.common.maintenance;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Guards the tenant API only. The platform API must stay available to end maintenance. */
@Configuration
public class MaintenanceWebConfig implements WebMvcConfigurer {

    private final MaintenanceInterceptor interceptor;

    public MaintenanceWebConfig(MaintenanceInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/v1/**").order(Ordered.HIGHEST_PRECEDENCE);
    }
}
