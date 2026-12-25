package com.gymvip.comms.infrastructure;

import com.gymvip.comms.domain.AttemptReservationConflictException;
import com.gymvip.comms.domain.CommunicationAttempt;
import com.gymvip.comms.domain.CommunicationAttemptStore;
import com.gymvip.comms.domain.CommunicationStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/** Keeps Spring Data and persistence exceptions behind the dispatch port. */
@Component
public class JpaCommunicationAttemptStore implements CommunicationAttemptStore {
    private final CommunicationAttemptRepository repository;

    public JpaCommunicationAttemptStore(CommunicationAttemptRepository repository) {
        this.repository = repository;
    }

    @Override public Optional<CommunicationAttempt> findByRequestId(String requestId) {
        return repository.findByRequestId(requestId);
    }

    @Override public Optional<CommunicationAttempt> findById(UUID id) {
        return repository.findById(id);
    }

    @Override public CommunicationAttempt save(CommunicationAttempt attempt) {
        return repository.save(attempt);
    }

    @Override public CommunicationAttempt saveAndFlush(CommunicationAttempt attempt) {
        try {
            return repository.saveAndFlush(attempt);
        } catch (DataIntegrityViolationException conflict) {
            throw new AttemptReservationConflictException(conflict);
        }
    }

    @Override public int claimRetry(UUID id, LocalDateTime now) {
        return repository.claimRetry(id, now);
    }

    @Override public int finishRetry(UUID id, int count, CommunicationStatus status, String externalId,
                                      String error, LocalDateTime sentAt, boolean discardRetryPayload, LocalDateTime now) {
        return repository.finishRetry(id, count, status, externalId, error, sentAt, discardRetryPayload, now);
    }
}
