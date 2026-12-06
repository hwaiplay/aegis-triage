package io.aegistriage.triage;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TriageSourceRepository extends Repository<TriageSource, Long> {

    TriageSource save(TriageSource source);

    Optional<TriageSource> findById(Long id);

    Optional<TriageSource> findByApiKeyHash(String apiKeyHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select source from TriageSource source where source.id = :id")
    Optional<TriageSource> findLockedById(@Param("id") Long id);
}
