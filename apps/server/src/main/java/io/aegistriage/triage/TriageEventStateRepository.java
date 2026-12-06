package io.aegistriage.triage;

import java.util.List;
import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface TriageEventStateRepository extends Repository<TriageEventState, Long> {

    TriageEventState save(TriageEventState state);

    Optional<TriageEventState> findById(Long id);

    List<TriageEventState> findByEvent_IdOrderByEventVersionAsc(Long eventId);
}
