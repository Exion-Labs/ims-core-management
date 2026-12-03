package com.ims.common.idempotency;

import com.ims.identity.spi.TenantReadPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyCleanupJobTest {

    @Mock
    private IdempotencyRecordRepository repository;

    @Mock
    private TenantReadPort tenantReadPort;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Test
    void purgeExpiredDeletesAcrossAllTenantsAndSumsCounts() {
        IdempotencyProperties props = new IdempotencyProperties();
        props.setTtl(Duration.ofHours(24));

        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        when(tenantReadPort.findAll()).thenReturn(List.of(
                new TenantReadPort.TenantSummary(t1, "A", "a", "ACTIVE", "USD", "UTC", Instant.now()),
                new TenantReadPort.TenantSummary(t2, "B", "b", "ACTIVE", "USD", "UTC", Instant.now())
        ));
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(repository.deleteByCreatedAtBefore(any())).thenReturn(3, 2);

        IdempotencyCleanupJob job = new IdempotencyCleanupJob(repository, props, tenantReadPort, transactionManager);
        int total = job.purgeExpired();

        assertThat(total).isEqualTo(5);
        verify(tenantReadPort).findAll();
    }
}
