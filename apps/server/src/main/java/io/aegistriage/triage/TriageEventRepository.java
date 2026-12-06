package io.aegistriage.triage;

import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface TriageEventRepository extends Repository<TriageEvent, Long> {

    TriageEvent save(TriageEvent event);

    Optional<TriageEvent> findById(Long id);

    Optional<TriageEvent> findBySource_IdAndSourceEventId(Long sourceId, String sourceEventId);
}
