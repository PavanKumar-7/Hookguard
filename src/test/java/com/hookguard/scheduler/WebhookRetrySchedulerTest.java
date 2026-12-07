package com.hookguard.scheduler;

import com.hookguard.exception.DeliveryNotEligibleException;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.service.DeliveryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WebhookRetrySchedulerTest {

    @Mock
    private WebhookEventJpaRepository eventRepository;

    @Mock
    private DeliveryService deliveryService;

    private WebhookRetryScheduler scheduler;

    @BeforeEach
    void setUp() {
        TransactionTemplate txTemplate = new TransactionTemplate(new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        });
        scheduler = new WebhookRetryScheduler(eventRepository, deliveryService, txTemplate, 20, 60);
    }

    @Test
    void recoversStaleEventsAndProcessesBatchIsolatingPerEventExceptions() {
        when(eventRepository.findEligibleEventIdsForDelivery(any(Instant.class), eq(PageRequest.of(0, 20))))
                .thenReturn(List.of(1L, 2L, 3L));
        when(deliveryService.deliverEvent(1L)).thenReturn(null);
        when(deliveryService.deliverEvent(2L))
                .thenThrow(new DeliveryNotEligibleException("Already claimed"));
        when(deliveryService.deliverEvent(3L)).thenReturn(null);

        int processed = scheduler.processDueEvents();

        assertThat(processed).isEqualTo(2);
        verify(eventRepository).recoverStaleProcessingEvents(any(Instant.class), any(Instant.class));
        verify(deliveryService).deliverEvent(1L);
        verify(deliveryService).deliverEvent(2L);
        verify(deliveryService).deliverEvent(3L);
    }
}
