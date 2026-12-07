package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "TM_TRIAGE_SOURCE")
public class TriageSource {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_SOURCE_SN")
    private Long id;

    @Column(name = "PROJECT_CD", nullable = false, length = 32, updatable = false)
    private String projectCode;

    @Column(name = "SOURCE_CD", nullable = false, length = 32, updatable = false)
    private String sourceCode;

    @Column(name = "SERVICE_NM", nullable = false, length = 64, updatable = false)
    private String serviceName;

    @Column(name = "ENVIRONMENT_CD", nullable = false, length = 16, updatable = false)
    private String environmentCode;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "API_KEY_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    private String apiKeyHash;

    @Column(name = "API_KEY_VERSION_CNT", nullable = false)
    private long apiKeyVersion;

    @Convert(converter = YesNoConverter.class)
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "USE_YN", nullable = false, columnDefinition = "CHAR(1)")
    private boolean enabled;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "DISABLED_DT", nullable = true, columnDefinition = "DATETIME(6)")
    private Instant disabledAt;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    private long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant createdAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    private Instant updatedAt;

    protected TriageSource() {
    }

    public static TriageSource register(
            String sourceCode,
            String serviceName,
            String apiKeyHash,
            Instant registeredAt) {

        TriageSource source = new TriageSource();
        source.projectCode = "SADARI";
        source.sourceCode = Objects.requireNonNull(sourceCode);
        source.serviceName = Objects.requireNonNull(serviceName);
        source.environmentCode = "prod";
        source.apiKeyHash = Objects.requireNonNull(apiKeyHash);
        source.apiKeyVersion = 1;
        source.enabled = true;
        source.createdAt = Objects.requireNonNull(registeredAt).truncatedTo(ChronoUnit.MICROS);
        source.updatedAt = source.createdAt;
        return source;
    }

    public void disable(Instant disabledAt) {

        this.disabledAt = Objects.requireNonNull(disabledAt).truncatedTo(ChronoUnit.MICROS);
        this.enabled = false;
        this.updatedAt = this.disabledAt;
    }

    public Long getId() {

        return id;
    }

    public String getSourceCode() {

        return sourceCode;
    }

    public String getProjectCode() {

        return projectCode;
    }

    public String getServiceName() {

        return serviceName;
    }

    public String getEnvironmentCode() {

        return environmentCode;
    }

    public boolean acceptsWebhook(String hash) {

        return enabled && disabledAt == null
                && MessageDigest.isEqual(apiKeyHash.getBytes(StandardCharsets.US_ASCII),
                    hash.getBytes(StandardCharsets.US_ASCII));
    }

    public boolean isEnabled() {

        return enabled;
    }

    public Instant getDisabledAt() {

        return disabledAt;
    }

    public long getVersion() {

        return version;
    }

}
