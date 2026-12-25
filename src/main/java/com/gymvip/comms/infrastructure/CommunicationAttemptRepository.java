package com.gymvip.comms.infrastructure;

import com.gymvip.comms.domain.ChannelType;
import com.gymvip.comms.domain.CommunicationAttempt;
import com.gymvip.comms.domain.CommunicationStatus;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CommunicationAttemptRepository extends JpaRepository<CommunicationAttempt, UUID>, JpaSpecificationExecutor<CommunicationAttempt> {

    Optional<CommunicationAttempt> findByRequestId(String requestId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Transactional
    Optional<CommunicationAttempt> findByExternalMessageId(String externalMessageId);

    // Commit ownership before contacting an external provider. An interrupted dispatch stays
    // SOLICITADO and requires reconciliation, rather than being sent a second time blindly.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("""
            update CommunicationAttempt a set a.status = com.gymvip.comms.domain.CommunicationStatus.SOLICITADO,
            a.attemptCount = a.attemptCount + 1, a.updatedAt = :now
            where a.id = :id and a.status = com.gymvip.comms.domain.CommunicationStatus.FALLIDO
            and a.attemptCount < 3 and a.retryPayload is not null
            and a.deliveredAt is null and a.readAt is null
            """)
    int claimRetry(@Param("id") UUID id, @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("""
            update CommunicationAttempt a set a.status = :status, a.externalMessageId = :externalId,
            a.errorMessage = :error, a.sentAt = :sentAt, a.updatedAt = :now,
            a.retryPayload = CASE WHEN :discardRetryPayload = true THEN null ELSE a.retryPayload END
            where a.id = :id and a.status = com.gymvip.comms.domain.CommunicationStatus.SOLICITADO
            and a.attemptCount = :count and a.deliveredAt is null and a.readAt is null
            """)
    int finishRetry(@Param("id") UUID id, @Param("count") int count,
                    @Param("status") CommunicationStatus status, @Param("externalId") String externalId,
                    @Param("error") String error, @Param("sentAt") LocalDateTime sentAt,
                    @Param("discardRetryPayload") boolean discardRetryPayload, @Param("now") LocalDateTime now);

    default Page<CommunicationAttempt> findWithFilters(
            CommunicationStatus status,
            ChannelType channel,
            String search,
            Pageable pageable
    ) {
        Specification<CommunicationAttempt> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (channel != null) {
                predicates.add(cb.equal(root.get("channel"), channel));
            }
            if (search != null && !search.isBlank()) {
                String escaped = search.trim().toLowerCase(Locale.ROOT)
                        .replace("\\", "\\\\")
                        .replace("%", "\\%")
                        .replace("_", "\\_");
                String pattern = "%" + escaped + "%";
                Predicate clientNamePredicate = cb.like(cb.lower(root.get("clientName")), pattern, '\\');
                Predicate recipientMaskedPredicate = cb.like(cb.lower(root.get("recipientMasked")), pattern, '\\');
                Predicate recipientPredicate = cb.like(cb.lower(root.get("recipient")), pattern, '\\');
                predicates.add(cb.or(clientNamePredicate, recipientMaskedPredicate, recipientPredicate));
            }
            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(new Predicate[0]));
        };
        return findAll(spec, pageable);
    }
}
