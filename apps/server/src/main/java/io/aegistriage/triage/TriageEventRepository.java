package io.aegistriage.triage;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TriageEventRepository extends Repository<TriageEvent, Long> {

    TriageEvent save(TriageEvent event);

    Optional<TriageEvent> findById(Long id);

    Optional<TriageEvent> findBySource_IdAndSourceEventId(Long sourceId, String sourceEventId);

    @Query("""
            select event from TriageEvent event join fetch event.source source
            left join TriageFingerprint fingerprint on fingerprint.id = event.fingerprintId
            where event.id = :id and source.projectCode = 'SADARI' and source.environmentCode = 'prod'
              and coalesce(fingerprint.retainUntil, event.retainUntil) > :now
            """)
    Optional<TriageEvent> findVisible(@Param("id") long id, @Param("now") Instant now);

    @Query("""
            select event from TriageEvent event join fetch event.source source
            left join TriageFingerprint fingerprint on fingerprint.id = event.fingerprintId
            where source.projectCode = 'SADARI' and source.environmentCode = 'prod'
              and coalesce(fingerprint.retainUntil, event.retainUntil) > :now
              and (:status is null or event.status = :status)
              and (:beforeId is null or event.id < :beforeId)
            order by event.id desc
            """)
    List<TriageEvent> findVisiblePage(@Param("status") TriageStatus status, @Param("beforeId") Long beforeId,
            @Param("now") Instant now, Pageable pageable);
}
