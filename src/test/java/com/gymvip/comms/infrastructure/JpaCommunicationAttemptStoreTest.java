package com.gymvip.comms.infrastructure;

import com.gymvip.comms.domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class JpaCommunicationAttemptStoreTest {
    private final CommunicationAttemptRepository repository = mock(CommunicationAttemptRepository.class);
    private final JpaCommunicationAttemptStore store = new JpaCommunicationAttemptStore(repository);

    private CommunicationAttempt attempt() {
        return new CommunicationAttempt(UUID.randomUUID(), "fixture-reservation", ChannelType.EMAIL,
                "synthetic@example.test", null, null, null, "account_email_change", "Reserved content");
    }

    @Test void reservationConflictIsTranslatedWithoutExposingDatabaseDetails() {
        var cause = new DataIntegrityViolationException("private database constraint detail");
        when(repository.saveAndFlush(any())).thenThrow(cause);
        var conflict = assertThrows(AttemptReservationConflictException.class, () -> store.saveAndFlush(attempt()));
        assertSame(cause, conflict.getCause());
        assertFalse(conflict.getMessage().contains("private database constraint detail"));
        verify(repository).saveAndFlush(any());
        verifyNoMoreInteractions(repository);
    }

    @Test void unavailablePersistenceIsNotClassifiedAsADuplicateReservation() {
        var cause = new DataAccessResourceFailureException("synthetic unavailable database");
        when(repository.saveAndFlush(any())).thenThrow(cause);
        assertSame(cause, assertThrows(DataAccessResourceFailureException.class, () -> store.saveAndFlush(attempt())));
    }

    @Test void lostOwnershipAndLateDeliveryKeepTheAtomicRepositoryResult() {
        UUID id = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.of(2026, 12, 6, 12, 0);
        when(repository.claimRetry(id, now)).thenReturn(0);
        when(repository.finishRetry(id, 2, CommunicationStatus.ACEPTADO_PROVEEDOR,
                "fixture-receipt", null, null, false, now)).thenReturn(0);
        assertEquals(0, store.claimRetry(id, now));
        assertEquals(0, store.finishRetry(id, 2, CommunicationStatus.ACEPTADO_PROVEEDOR,
                "fixture-receipt", null, null, false, now));
        verify(repository).claimRetry(id, now);
        verify(repository).finishRetry(id, 2, CommunicationStatus.ACEPTADO_PROVEEDOR,
                "fixture-receipt", null, null, false, now);
        verifyNoMoreInteractions(repository);
    }

    @Test void racedEmailReservationReturnsTheExistingReceiptWithoutProviderContact() {
        var existing = attempt();
        CommunicationAttemptStore port = mock(CommunicationAttemptStore.class);
        when(port.findByRequestId("EMAIL-SECURITY-fixture-key"))
                .thenReturn(Optional.empty(), Optional.of(existing));
        when(port.saveAndFlush(any())).thenThrow(new AttemptReservationConflictException(
                new IllegalStateException("synthetic reservation race")));
        EmailSender email = mock(EmailSender.class);
        WhatsAppSender whatsapp = mock(WhatsAppSender.class);
        var service = new WhatsAppService(whatsapp, port, email, new JacksonRetryPayloadCodec());

        var result = service.processEmailRequest("synthetic@example.test", "Fixture", "account_email_change",
                Map.of("idempotencyKey", "fixture-key"));

        assertEquals(existing.getId(), result.id());
        assertEquals(existing.getStatus(), result.status());
        verifyNoInteractions(email, whatsapp);
    }
}
