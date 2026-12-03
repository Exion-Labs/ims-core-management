package com.ims.entitlement.infrastructure.aspect;

import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RequiresFeatureAspectTest {

    @Mock
    private EntitlementFacade entitlementFacade;

    @Mock
    private JoinPoint joinPoint;

    @Mock
    private MethodSignature methodSignature;

    @RequiresFeature(Feature.API_ACCESS)
    static class AnnotatedService {
        public void classGuarded() {}

        @RequiresFeature(Feature.BARCODES)
        public void methodGuarded() {}
    }

    static class PlainService {
        public void unguarded() {}
    }

    @Test
    void enforcesMethodAnnotationBeforeClassAnnotation() throws NoSuchMethodException {
        RequiresFeatureAspect aspect = new RequiresFeatureAspect(entitlementFacade);
        Method method = AnnotatedService.class.getMethod("methodGuarded");
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getMethod()).thenReturn(method);

        aspect.enforceFeature(joinPoint);

        verify(entitlementFacade).requireFeature(Feature.BARCODES);
    }

    @Test
    void fallsBackToClassAnnotationWhenMethodNotAnnotated() throws NoSuchMethodException {
        RequiresFeatureAspect aspect = new RequiresFeatureAspect(entitlementFacade);
        Method method = AnnotatedService.class.getMethod("classGuarded");
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getMethod()).thenReturn(method);
        when(joinPoint.getTarget()).thenReturn(new AnnotatedService());

        aspect.enforceFeature(joinPoint);

        verify(entitlementFacade).requireFeature(Feature.API_ACCESS);
    }

    @Test
    void skipsWhenNeitherMethodNorClassIsAnnotated() throws NoSuchMethodException {
        RequiresFeatureAspect aspect = new RequiresFeatureAspect(entitlementFacade);
        Method method = PlainService.class.getMethod("unguarded");
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getMethod()).thenReturn(method);
        when(joinPoint.getTarget()).thenReturn(new PlainService());

        aspect.enforceFeature(joinPoint);

        verifyNoInteractions(entitlementFacade);
    }
}
