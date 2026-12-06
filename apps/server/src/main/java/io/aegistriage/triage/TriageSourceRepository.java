package io.aegistriage.triage;

import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface TriageSourceRepository extends Repository<TriageSource, Long> {

    TriageSource save(TriageSource source);

    Optional<TriageSource> findById(Long id);
}
