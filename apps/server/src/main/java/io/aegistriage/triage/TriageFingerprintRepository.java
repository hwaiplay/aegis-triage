package io.aegistriage.triage;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TriageFingerprintRepository extends Repository<TriageFingerprint, Long> {

    TriageFingerprint save(TriageFingerprint group);

    Optional<TriageFingerprint> findById(Long id);

    List<TriageFingerprint> findByIdIn(Collection<Long> ids);

    @Query("""
            select fingerprint from TriageFingerprint fingerprint
            where fingerprint.sourceId = :sourceId and fingerprint.algorithmVersion = :algorithmVersion
              and fingerprint.hash = :hash and fingerprint.expiresAt > :now
            """)
    List<TriageFingerprint> findUnexpired(@Param("sourceId") Long sourceId,
            @Param("algorithmVersion") String algorithmVersion, @Param("hash") String hash,
            @Param("now") Instant now, Pageable pageable);
}
