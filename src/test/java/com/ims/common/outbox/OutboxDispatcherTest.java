package com.ims.common.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxDispatcherTest {

    @Mock
    private OutboxEventRepository repository;

    @Mock
    private OutboxEventHandler handler;

    @Mock
    private TransactionTemplate transactionTemplate;

    @SuppressWarnings("unchecked")
    private void stubTxExecute() {
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<Integer> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
    }

    @Test
    void dispatchBatchPublishesSupportedEvents() throws Exception {
        stubTxExecute();
        OutboxEvent event = new OutboxEvent();
        event.setId(UUID.randomUUID());
        event.setTenantId(UUID.randomUUID());
        event.setEventType("STOCK_LOW");
        event.setAttempts(0);

        when(repository.findReadyForDispatch(eq("PENDING"), any(), any(Pageable.class)))
                .thenReturn(List.of(event));
        when(handler.supports("STOCK_LOW")).thenReturn(true);

        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, List.of(handler), transactionTemplate);
        int processed = dispatcher.dispatchBatch();

        assertThat(processed).isEqualTo(1);
        assertThat(event.getStatus()).isEqualTo("PUBLISHED");
        assertThat(event.getPublishedAt()).isNotNull();
        assertThat(event.getLastError()).isNull();
        verify(handler).handle(event);
        verify(repository).save(event);
    }

    @Test
    void dispatchBatchRetriesWithBackoffAndDeadLettersAfterMaxAttempts() throws Exception {
        stubTxExecute();
        OutboxEvent retrying = new OutboxEvent();
        retrying.setId(UUID.randomUUID());
        retrying.setTenantId(UUID.randomUUID());
        retrying.setEventType("WEBHOOK");
        retrying.setAttempts(1);

        OutboxEvent deadLetter = new OutboxEvent();
        deadLetter.setId(UUID.randomUUID());
        deadLetter.setTenantId(UUID.randomUUID());
        deadLetter.setEventType("WEBHOOK");
        deadLetter.setAttempts(4);

        when(repository.findReadyForDispatch(eq("PENDING"), any(), any(Pageable.class)))
                .thenReturn(List.of(retrying, deadLetter));
        when(handler.supports("WEBHOOK")).thenReturn(true);
        doThrow(new IllegalStateException("delivery failed")).when(handler).handle(any());

        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, List.of(handler), transactionTemplate);
        dispatcher.pollAndDispatch();

        assertThat(retrying.getStatus()).isEqualTo("PENDING");
        assertThat(retrying.getAttempts()).isEqualTo(2);
        assertThat(retrying.getLastError()).contains("delivery failed");

        assertThat(deadLetter.getStatus()).isEqualTo("DEAD_LETTER");
        assertThat(deadLetter.getAttempts()).isEqualTo(5);
    }
}
