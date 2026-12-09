package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 내용 삭제와 별개로 보존하는 원문 없는 재사용 차단 식별자. */
@Entity
@Immutable
@Table(name = "TB_TRIAGE_REPLAY_GUARD")
public class TriageReplayGuard {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_REPLAY_GUARD_SN")
    private Long id;

    @Column(name = "DOMAIN_CD", nullable = false, length = 16)
    private String domain;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "IDENTITY_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    private String hash;

    @Column(name = "TRIAGE_SOURCE_SN", nullable = false)
    private Long sourceId;

    @Column(name = "ORIGINAL_EVENT_SN", nullable = false)
    private Long eventId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    private Instant createdAt;

    protected TriageReplayGuard() {
    }

    public static String eventHash(long sourceId, String sourceEventId) {

        return digest("EVENT|" + sourceId + "|" + canonical(sourceEventId));
    }

    public static String decisionHash(String actorId, String keyHash) {

        if (!keyHash.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("INVALID_REPLAY_IDENTITY");
        }
        return digest("DECISION|" + canonical(actorId) + "|" + keyHash);
    }

    public static boolean exists(EntityManager manager, String domain, String hash) {

        return !manager.createQuery("select guard.id from TriageReplayGuard guard "
                + "where guard.domain=:domain and guard.hash=:hash", Long.class)
                .setParameter("domain", domain).setParameter("hash", hash).setMaxResults(1).getResultList().isEmpty();
    }

    public static void reserve(EntityManager manager, String domain, String hash,
            long sourceId, long eventId, Instant now) {

        TriageReplayGuard guard = new TriageReplayGuard();
        guard.domain = domain;
        guard.hash = hash;
        guard.sourceId = sourceId;
        guard.eventId = eventId;
        guard.createdAt = now;
        manager.persist(guard);
    }

    private static String canonical(String value) {

        if (value == null || value.isEmpty() || !value.matches("[\\x20-\\x7e]+") || value.contains("|")) {
            throw new IllegalArgumentException("INVALID_REPLAY_IDENTITY");
        }
        // 기존 ascii_bin PAD SPACE와 같은 후행 ASCII 공백 정규화
        return value.replaceFirst(" +$", "");
    }

    private static String digest(String value) {

        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }
}
