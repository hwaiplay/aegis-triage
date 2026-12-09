package io.aegistriage.database;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 서버가 강제하는 읽기 전용 스냅샷의 보관 검토 보고서. 삭제 또는 실행 권한을 부여하지 않음. */
public final class RetentionAudit {

    private static final int QUERY_TIMEOUT_SECONDS = 10;
    private static final String SQL = loadSql();
    private static final String[] COMPONENTS = {
        "EVENT", "STATE", "JOB", "ATTEMPT", "ANALYSIS", "NOTIFICATION", "ACTION", "DECISION", "EXECUTION"
    };

    private RetentionAudit() {
    }

    public static void main(String[] args) {

        try {
            int limit = parseLimit(args);
            Settings settings = settings(System.getenv());
            Properties properties = connectionProperties(settings);
            try (var executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
                    Connection connection = DriverManager.getConnection(settings.url(), properties)) {
                connection.setNetworkTimeout(executor, 15000);
                // 독립 관리 명령의 안전한 TSV 출력. 앱 로그나 업무 원문을 출력하지 않음.
                System.out.print(audit(connection, limit).toTsv());
            }
        } catch (IllegalArgumentException exception) {
            System.err.println("RETENTION_AUDIT_INVALID_CONFIGURATION");
            System.exit(2);
        } catch (SQLException exception) {
            System.err.println("RETENTION_AUDIT_DATABASE_FAILED");
            System.exit(1);
        }
    }

    public static Report audit(Connection connection, int limit) throws SQLException {

        validateLimit(limit);
        try (var deadline = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory())) {
            var cancellation = deadline.schedule(() -> {
                try {
                    connection.abort(Runnable::run);
                } catch (SQLException ignored) {
                    // 전체 기한 종료 시 연결 중단 시도. 쿼리/네트워크 제한도 별도 적용
                }
            }, 30, TimeUnit.SECONDS);
            try {
                Instant auditedAt = beginSnapshot(connection);
                try {
                    return readSnapshot(connection, auditedAt, limit);
                } finally {
                    connection.rollback();
                }
            } finally {
                cancellation.cancel(false);
            }
        }
    }

    static Instant beginSnapshot(Connection connection) throws SQLException {

        if (!connection.getAutoCommit()) {
            throw new IllegalArgumentException("독립 연결만 사용할 수 있습니다.");
        }
        String catalog = connection.getCatalog();
        if (catalog == null || !catalog.matches("aegis_triage_(?:prod|test(?:_[a-z0-9]+)?)")) {
            throw new IllegalArgumentException("이지스 전용 DB가 필요합니다.");
        }
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        connection.setReadOnly(true);
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            // 드라이버 readOnlyPropagatesToServer 설정과 무관하게 서버에서 쓰기 차단
            statement.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try (ResultSet rows = statement.executeQuery("SELECT UTC_TIMESTAMP(6)")) {
                rows.next();
                return rows.getTimestamp(1, utc()).toInstant();
            }
        }
    }

    static Report readSnapshot(Connection connection, Instant auditedAt, int limit) throws SQLException {

        validateLimit(limit);
        List<Candidate> candidates = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.setTimestamp(1, Timestamp.from(auditedAt), utc());
            statement.setInt(2, limit + 1);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    List<Long> counts = new ArrayList<>();
                    for (String component : COMPONENTS) {
                        counts.add(rows.getLong(component + "_CNT"));
                    }
                    Long representative = rows.getObject("REPRESENTATIVE_EVENT_SN", Long.class);
                    candidates.add(new Candidate(
                            rows.getString("UNIT_TYPE_CD"),
                            rows.getLong("UNIT_SN"),
                            rows.getLong("TRIAGE_SOURCE_SN"),
                            representative,
                            rows.getTimestamp("RETAIN_UNTIL_DT", utc()).toInstant(),
                            List.copyOf(counts),
                            rows.getString("REASONS_CN")));
                }
            }
        }
        boolean hasMore = candidates.size() > limit;
        return new Report(auditedAt, limit, hasMore,
                List.copyOf(candidates.subList(0, Math.min(limit, candidates.size()))));
    }

    static int parseLimit(String[] args) {

        if (args.length == 0) {
            return 100;
        }
        if (args.length != 2 || !"--limit".equals(args[0]) || !args[1].matches("[1-9][0-9]{0,3}")) {
            throw new IllegalArgumentException("--limit 1~1000만 허용합니다.");
        }
        int limit = Integer.parseInt(args[1]);
        validateLimit(limit);
        return limit;
    }

    static Settings settings(Map<String, String> environment) {

        String url = required(environment, "AEGIS_RETENTION_DB_URL");
        if (!url.startsWith("jdbc:mysql://") || url.contains("\n") || url.contains("\r")) {
            throw new IllegalArgumentException("단일 MySQL JDBC 주소가 필요합니다.");
        }
        URI address = URI.create(url.substring("jdbc:".length()));
        if (address.getHost() == null || address.getUserInfo() != null || address.getFragment() != null
                || !address.getPath().matches("/aegis_triage_(?:prod|test(?:_[a-z0-9]+)?)")) {
            throw new IllegalArgumentException("단일 이지스 DB 주소가 필요합니다.");
        }
        Set<String> seen = new HashSet<>();
        boolean verifiedIdentity = false;
        boolean legacyTlsOption = false;
        for (String option : address.getRawQuery() == null ? new String[0] : address.getRawQuery().split("&")) {
            String key = URLDecoder.decode(option.split("=", 2)[0], StandardCharsets.UTF_8)
                    .toLowerCase(Locale.ROOT);
            if (!seen.add(key) || Set.of("connecttimeout", "sockettimeout", "user", "password", "useconfigs",
                    "propertiestransform", "trustcertificatekeystorepassword", "clientcertificatekeystorepassword").contains(key) || key.startsWith("autoreconnect")) {
                throw new IllegalArgumentException("관리 명령의 제한을 덮어쓸 수 없습니다.");
            }
            verifiedIdentity |= option.equals("sslMode=VERIFY_IDENTITY");
            legacyTlsOption |= Set.of("usessl", "requiressl", "verifyservercertificate").contains(key);
        }
        // 실제 드라이버가 인식하는 정확한 옵션만 허용하여 URL 해석 차이로 인한 TLS 완화 방지
        if (address.getPath().equals("/aegis_triage_prod") && (!verifiedIdentity || legacyTlsOption)) {
            throw new IllegalArgumentException("운영 DB의 명시적 서버 신원 검증이 필요합니다.");
        }
        return new Settings(url, required(environment, "AEGIS_RETENTION_DB_USERNAME"),
                required(environment, "AEGIS_RETENTION_DB_PASSWORD"),
                environment.get("AEGIS_RETENTION_DB_TRUSTSTORE_PASSWORD"));
    }

    static Properties connectionProperties(Settings settings) {

        Properties properties = new Properties();
        properties.setProperty("user", settings.username());
        properties.setProperty("password", settings.password());
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "15000");
        properties.setProperty("autoReconnect", "false");
        if (settings.truststorePassword() != null) {
            properties.setProperty("trustCertificateKeyStorePassword", settings.truststorePassword());
        }
        return properties;
    }

    private static String required(Map<String, String> environment, String name) {

        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("필수 설정 누락");
        }
        return value;
    }

    private static void validateLimit(int limit) {

        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("허용 개수 범위 초과");
        }
    }

    private static Calendar utc() {

        return Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    }

    private static String loadSql() {

        try (var stream = RetentionAudit.class.getResourceAsStream("retention-audit.sql")) {
            if (stream == null) {
                throw new IllegalStateException("보관 감사 SQL 누락");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("보관 감사 SQL 읽기 실패");
        }
    }

    record Settings(String url, String username, String password, String truststorePassword) {

        @Override
        public String toString() {

            return "RetentionAudit.Settings[redacted]";
        }
    }

    public record Candidate(String kind, long id, long sourceId, Long representativeId,
            Instant retainUntil, List<Long> counts, String reasons) {

        public String status() {

            return reasons.isEmpty() ? "REVIEW_CANDIDATE" : "BLOCKED";
        }
    }

    public record Report(Instant auditedAt, int limit, boolean hasMore, List<Candidate> candidates) {

        public String toTsv() {

            StringBuilder output = new StringBuilder("RETENTION_AUDIT_V1\tauditedAt=").append(auditedAt)
                    .append("\tlimit=").append(limit).append("\thasMore=").append(hasMore)
                    .append("\treturned=").append(candidates.size())
                    .append("\tpartialReview=true\tdeleteAuthorized=false\n")
                    .append("EXCLUDED\tSOURCE,TARGET_REGISTRY,PERIOD_BUDGETS,GLOBAL_GATES,FLYWAY,BACKUP_FILES\n")
                    .append("kind\tid\tsourceId\trepresentativeId\tretainUntil\tstatus");
            for (String component : COMPONENTS) {
                output.append('\t').append(component).append("_CNT");
            }
            output.append("\treasons\n");
            for (Candidate candidate : candidates) {
                output.append(candidate.kind()).append('\t').append(candidate.id()).append('\t')
                        .append(candidate.sourceId()).append('\t').append(candidate.representativeId()).append('\t')
                        .append(candidate.retainUntil()).append('\t').append(candidate.status());
                for (long count : candidate.counts()) {
                    output.append('\t').append(count);
                }
                output.append('\t').append(candidate.reasons()).append('\n');
            }
            return output.toString();
        }
    }
}
