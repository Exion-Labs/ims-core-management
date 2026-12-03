package com.ims.partner.application;

import com.ims.common.audit.AuditRecorder;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantReadPort;
import com.ims.partner.domain.model.ExchangeRate;
import com.ims.partner.infrastructure.persistence.ExchangeRateRepository;
import com.ims.partner.spi.ExchangeRateUpdatedEvent;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CurrencyServiceTest {

    @Mock
    private ExchangeRateRepository exchangeRateRepository;

    @Mock
    private TenantReadPort tenantReadPort;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private AuditRecorder auditRecorder;

    @InjectMocks
    private CurrencyService service;

    @Test
    void seedDefaultRatesAndListAndGetBaseCurrency() {
        when(exchangeRateRepository.findByBaseCurrencyAndTargetCurrency(anyString(), anyString()))
                .thenReturn(Optional.empty());
        service.ensureDefaultRatesSeeded();
        verify(exchangeRateRepository, times(8)).save(any(ExchangeRate.class));

        ExchangeRate eur = new ExchangeRate();
        eur.setBaseCurrency("USD");
        eur.setTargetCurrency("EUR");
        eur.setRate(new BigDecimal("0.92"));
        when(exchangeRateRepository.findAllByOrderByTargetCurrencyAsc()).thenReturn(List.of(eur));
        assertThat(service.listExchangeRates()).containsExactly(eur);

        when(tenantReadPort.getCurrentTenantBaseCurrency()).thenReturn("USD");
        assertThat(service.getTenantBaseCurrency()).isEqualTo("USD");
    }

    @Test
    void upsertExchangeRateValidatesAndPublishesEvent() {
        assertThatThrownBy(() -> service.upsertExchangeRate("US", BigDecimal.ONE))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.upsertExchangeRate("EUR", BigDecimal.ZERO))
                .isInstanceOf(ValidationException.class);

        when(exchangeRateRepository.findByBaseCurrencyAndTargetCurrency("USD", "EUR"))
                .thenReturn(Optional.empty());
        when(exchangeRateRepository.saveAndFlush(any(ExchangeRate.class))).thenAnswer(inv -> {
            ExchangeRate er = inv.getArgument(0);
            er.setId(UUID.randomUUID());
            return er;
        });

        TenantContext.runAs(UUID.randomUUID(), () -> {
            ExchangeRate saved = service.upsertExchangeRate("eur", new BigDecimal("0.91"));
            assertThat(saved.getTargetCurrency()).isEqualTo("EUR");
            assertThat(saved.getRate()).isEqualByComparingTo("0.91");
        });
        verify(auditRecorder).record(any());
        verify(eventPublisher).publishEvent(any(ExchangeRateUpdatedEvent.class));
    }

    @Test
    void convertHandlesNullSameCurrencyAndPivotConversion() {
        assertThat(service.convert(null, "USD", "EUR")).isEqualByComparingTo("0");
        assertThat(service.convert(new BigDecimal("50"), "EUR", "EUR")).isEqualByComparingTo("50");

        ExchangeRate eur = new ExchangeRate();
        eur.setRate(new BigDecimal("0.50"));
        when(exchangeRateRepository.findByBaseCurrencyAndTargetCurrency("USD", "EUR")).thenReturn(Optional.of(eur));
        when(exchangeRateRepository.findByBaseCurrencyAndTargetCurrency("USD", "GBP")).thenReturn(Optional.empty());

        BigDecimal converted = service.convert(new BigDecimal("100"), "EUR", "GBP");
        assertThat(converted).isEqualByComparingTo("158.0000"); // 100 / 0.5 * 0.79
    }
}
