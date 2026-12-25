package com.gymvip.comms.domain;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/** Persistence operations required by dispatch orchestration. */
public interface CommunicationAttemptStore {
    Optional<CommunicationAttempt> findByRequestId(String requestId);
    Optional<CommunicationAttempt> findById(UUID id);
    CommunicationAttempt save(CommunicationAttempt attempt);

    /** Reserve and flush before dispatch; conflicts must not trigger a second send. */
    CommunicationAttempt saveAndFlush(CommunicationAttempt attempt);

    /** Atomically commit retry ownership before contacting a provider. */
    int claimRetry(UUID id, LocalDateTime now);

    /** Finalize only the claimed attempt without overwriting confirmed delivery. */
    int finishRetry(UUID id, int count, CommunicationStatus status, String externalId,
                    String error, LocalDateTime sentAt, boolean discardRetryPayload, LocalDateTime now);
}
