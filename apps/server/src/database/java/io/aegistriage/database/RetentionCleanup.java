package io.aegistriage.database;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 정확한 사건 묶음 하나만 잠금 아래 재검증하는 명시적 관리 명령. 외부 호출과 자동 재시도 없음. */
public final class RetentionCleanup {

    private static final String CHECK_SQL = loadSql();
    private static final int MAX_EVENTS = 100;
    private static final int MAX_ROWS = 5000;
    private static final List<String> CHILDREN = List.of("CT_TRIAGE_ANALYSIS_JOB", "CT_TRIAGE_ANALYSIS_ATTEMPT",
            "CT_TRIAGE_ANALYSIS", "CT_TRIAGE_ACTION", "TH_TRIAGE_ACTION_DECISION", "CT_TRIAGE_NOTIFICATION",
            "CT_TRIAGE_ACTION_EXECUTION", "TH_TRIAGE_EVENT_STATE");
    private static final List<String> DELETE_ORDER = List.of("CT_TRIAGE_ACTION_EXECUTION", "TH_TRIAGE_EVENT_STATE",
            "TH_TRIAGE_ACTION_DECISION", "CT_TRIAGE_NOTIFICATION", "CT_TRIAGE_ACTION", "CT_TRIAGE_ANALYSIS",
            "CT_TRIAGE_ANALYSIS_ATTEMPT", "CT_TRIAGE_ANALYSIS_JOB");

    private RetentionCleanup() {
    }

    public static void main(String[] args) {

        try {
            boolean scanning = args.length > 0 && args[0].equals("--scan");
            Command command = scanning ? null : parse(args);
            Map<String, String> environment = new HashMap<>();
            for (String suffix : List.of("URL", "USERNAME", "PASSWORD", "TRUSTSTORE_PASSWORD")) {
                String value = System.getenv("AEGIS_CLEANUP_DB_" + suffix);
                if (value != null) {
                    environment.put("AEGIS_RETENTION_DB_" + suffix, value);
                }
            }
            var settings = RetentionAudit.settings(environment);
            Properties properties = RetentionAudit.connectionProperties(settings);
            try (var network = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
                    Connection connection = DriverManager.getConnection(settings.url(), properties)) {
                connection.setNetworkTimeout(network, 15000);
                if (scanning) {
                    System.out.print(scan(connection, parseCursor(args)));
                } else if (command == null) {
                    System.out.print(RetentionAudit.audit(connection, 100).toTsv());
                } else {
                    Result result = execute(connection, command);
                    // 독립 관리 명령의 정적 결과와 숫자 식별자만 출력
                    System.out.println("RETENTION_CLEANUP_V1\tkind=" + command.kind() + "\tid=" + command.id()
                            + "\tresult=" + result.status() + "\treason=" + result.reason()
                            + "\tevents=" + result.events() + "\trows=" + result.rows());
                    if (result.status().equals("RECHECK_REQUIRED") || result.status().equals("ROLLED_BACK")) {
                        System.exit(1);
                    }
                }
            }
        } catch (IllegalArgumentException exception) {
            System.err.println("RETENTION_CLEANUP_INVALID_CONFIGURATION");
            System.exit(2);
        } catch (SQLException exception) {
            System.err.println("RETENTION_CLEANUP_DATABASE_FAILED");
            System.exit(1);
        }
    }

    /** 다음 작은 구간만 열거합니다. 결과는 삭제 승인이 아니며 각 대상은 execute에서 다시 검증합니다. */
    public static String scan(Connection connection, Command cursor) throws SQLException {

        RetentionAudit.beginSnapshot(connection);
        try {
            requireSchema(connection);
            String query = "SELECT KIND_CD, UNIT_SN FROM ("
                    + "SELECT 'GROUP' AS KIND_CD, TRIAGE_FINGERPRINT_SN AS UNIT_SN FROM TB_TRIAGE_FINGERPRINT "
                    + "WHERE RETAIN_UNTIL_DT <= UTC_TIMESTAMP(6) UNION ALL "
                    + "SELECT 'LEGACY', TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT "
                    + "WHERE TRIAGE_FINGERPRINT_SN IS NULL AND RETAIN_UNTIL_DT <= UTC_TIMESTAMP(6)) units "
                    + "WHERE (?='' OR KIND_CD > ? OR (KIND_CD=? AND UNIT_SN>?)) "
                    + "ORDER BY KIND_CD, UNIT_SN LIMIT 11";
            try (PreparedStatement statement = prepare(connection, query)) {
                String kind = cursor == null ? "" : cursor.kind();
                statement.setString(1, kind);
                statement.setString(2, kind);
                statement.setString(3, kind);
                statement.setLong(4, cursor == null ? 0 : cursor.id());
                StringBuilder output = new StringBuilder("RETENTION_SCAN_V1\tlimit=10\tdeleteAuthorized=false\n");
                String last = "";
                int count = 0;
                boolean more = false;
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        if (count++ == 10) {
                            more = true;
                            break;
                        }
                        last = rows.getString(1) + "\t" + rows.getLong(2);
                        output.append("CANDIDATE\t").append(last).append('\n');
                    }
                }
                output.append("CURSOR\t").append(more ? last : "RESET").append('\n');
                return output.toString();
            }
        } finally {
            connection.rollback();
        }
    }

    static Command parseCursor(String[] args) {

        if (args.length == 1 && args[0].equals("--scan")) {
            return null;
        }
        if (args.length != 5 || !args[0].equals("--scan")) {
            throw new IllegalArgumentException("INVALID_SCAN_CURSOR");
        }
        return parse(java.util.Arrays.copyOfRange(args, 1, args.length));
    }

    public static Result execute(Connection connection, Command command) throws SQLException {

        if (!connection.getAutoCommit() || connection.getCatalog() == null
                || !connection.getCatalog().matches("aegis_triage_(?:prod|test(?:_[a-z0-9]+)?)")) {
            throw new IllegalArgumentException("독립된 이지스 DB 연결이 필요합니다.");
        }
        boolean committing = false;
        try (var deadline = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory())) {
            var cancellation = deadline.schedule(() -> {
                try {
                    connection.abort(Runnable::run);
                } catch (SQLException ignored) {
                    // 중단 결과는 호출 경로의 정적 실패 결과로 보고
                }
            }, 45, TimeUnit.SECONDS);
            try {
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                connection.setReadOnly(!command.apply());
                sql(connection, "SET SESSION innodb_lock_wait_timeout=2");
                connection.setAutoCommit(false);
                sql(connection, command.apply() ? "START TRANSACTION READ WRITE" : "START TRANSACTION READ ONLY");
                requireSchema(connection);
                if (command.apply()) {
                    requireSingleLock(connection, "SELECT TRIAGE_AI_BUDGET_SN FROM TB_TRIAGE_AI_BUDGET "
                            + "WHERE SCOPE_CD='AEGIS' AND PERIOD_CD='GLOBAL' FOR SHARE");
                    requireSingleLock(connection, "SELECT TRIAGE_NOTIFICATION_GATE_SN FROM TB_TRIAGE_NOTIFICATION_GATE "
                            + "WHERE TARGET_REFERENCE_CN='operator-review' FOR SHARE");
                }
                Long sourceId = source(connection, command);
                if (sourceId == null) {
                    connection.rollback();
                    return new Result("NOOP", "TARGET_ABSENT", 0, 0);
                }
                List<Long> events = members(connection, command, sourceId);
                if (events.isEmpty()) {
                    boolean absent = command.kind().equals("LEGACY")
                            && number(connection, "SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?",
                                List.of(command.id())) == 0;
                    connection.rollback();
                    return new Result(absent ? "NOOP" : "SKIPPED", "EMPTY_OR_CHANGED_TARGET", 0, 0);
                }
                if (events.size() > MAX_EVENTS) {
                    connection.rollback();
                    return new Result("SKIPPED", "BUNDLE_TOO_LARGE", events.size(), 0);
                }
                if (command.apply()) {
                    int remaining = MAX_ROWS - events.size() - (command.kind().equals("GROUP") ? 1 : 0);
                    for (String table : CHILDREN) {
                        remaining -= lockChildren(connection, table, events, remaining);
                    }
                    // 실행기는 SOURCE 이후에 이 게이트를 잠그므로 마지막에 획득
                    requireSingleLock(connection, "SELECT TRIAGE_EXECUTION_GATE_SN FROM TB_TRIAGE_EXECUTION_GATE "
                            + "WHERE TRIAGE_EXECUTION_GATE_SN=1 FOR SHARE");
                }
                Instant now = scalarTime(connection);
                Validation validation = validate(connection, command, sourceId, events, now);
                if (!validation.reason().isEmpty()) {
                    connection.rollback();
                    return new Result("SKIPPED", validation.reason(), events.size(), validation.rows());
                }
                if (!command.apply()) {
                    connection.rollback();
                    return new Result("PREVIEW", "ELIGIBLE_REQUIRES_EXPLICIT_APPLY", events.size(), validation.rows());
                }
                for (String table : List.of("CT_TRIAGE_ANALYSIS_JOB", "CT_TRIAGE_ANALYSIS_ATTEMPT",
                        "CT_TRIAGE_NOTIFICATION", "CT_TRIAGE_ACTION_EXECUTION")) {
                    change(connection, "UPDATE " + table + " SET VERSION_CNT=VERSION_CNT+1 WHERE "
                            + eventPredicate(table, events.size()), events);
                }
                for (String table : DELETE_ORDER) {
                    change(connection, "DELETE FROM " + table + " WHERE "
                            + eventPredicate(table, events.size()), events);
                }
                if (command.kind().equals("GROUP")) {
                    change(connection, "UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=NULL "
                            + "WHERE TRIAGE_FINGERPRINT_SN=? AND TRIAGE_SOURCE_SN=?", List.of(command.id(), sourceId));
                }
                List<Long> eventScope = new ArrayList<>(events);
                eventScope.add(sourceId);
                change(connection, "DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN IN (" + marks(events.size())
                        + ") AND TRIAGE_SOURCE_SN=?", eventScope);
                if (command.kind().equals("GROUP")) {
                    change(connection, "DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_FINGERPRINT_SN=? "
                            + "AND TRIAGE_SOURCE_SN=?", List.of(command.id(), sourceId));
                }
                committing = true;
                connection.commit();
                return new Result("DELETED", "RETENTION_EXPIRED", events.size(), validation.rows());
            } catch (SQLException exception) {
                if (committing) {
                    return new Result("RECHECK_REQUIRED", "COMMIT_RESULT_UNKNOWN", 0, 0);
                }
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    return new Result("RECHECK_REQUIRED", "ROLLBACK_UNCONFIRMED", 0, 0);
                }
                boolean limited = "54000".equals(exception.getSQLState());
                return new Result(limited || exception.getErrorCode() == 1205 || exception.getErrorCode() == 1213
                        ? "SKIPPED" : "ROLLED_BACK", limited ? "BUNDLE_TOO_LARGE" : "DATABASE_OPERATION_FAILED", 0, 0);
            } finally {
                cancellation.cancel(false);
            }
        }
    }

    private static Long source(Connection connection, Command command) throws SQLException {

        String table = command.kind().equals("GROUP") ? "TB_TRIAGE_FINGERPRINT" : "CT_TRIAGE_EVENT";
        String key = command.kind().equals("GROUP") ? "TRIAGE_FINGERPRINT_SN" : "TRIAGE_EVENT_SN";
        try (PreparedStatement query = prepare(connection, "SELECT TRIAGE_SOURCE_SN FROM " + table
                + " WHERE " + key + "=?")) {
            query.setLong(1, command.id());
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                long source = rows.getLong(1);
                if (command.apply()) {
                    lock(connection, "SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN=? "
                            + "FOR SHARE", List.of(source));
                    if (command.kind().equals("GROUP")) {
                        if (ids(connection, "SELECT TRIAGE_FINGERPRINT_SN FROM TB_TRIAGE_FINGERPRINT "
                                + "WHERE TRIAGE_FINGERPRINT_SN=? FOR UPDATE", List.of(command.id())).isEmpty()) {
                            return null;
                        }
                    }
                }
                return source;
            }
        }
    }

    private static List<Long> members(Connection connection, Command command, long source) throws SQLException {

        String predicate = command.kind().equals("GROUP") ? "TRIAGE_FINGERPRINT_SN=?"
                : "TRIAGE_EVENT_SN=? AND TRIAGE_FINGERPRINT_SN IS NULL";
        String query = "SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN=? AND " + predicate
                + " ORDER BY TRIAGE_EVENT_SN LIMIT 101" + (command.apply() ? " FOR UPDATE" : "");
        return ids(connection, query, List.of(source, command.id()));
    }

    private static Validation validate(Connection connection, Command command, long source,
            List<Long> events, Instant now) throws SQLException {

        long count;
        try (PreparedStatement statement = prepare(connection, CHECK_SQL)) {
            statement.setString(1, command.kind());
            statement.setLong(2, command.id());
            statement.setString(3, command.kind());
            statement.setLong(4, command.id());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || rows.getLong("TRIAGE_SOURCE_SN") != source) {
                    return new Validation("TARGET_CHANGED", 0);
                }
                if (rows.getTimestamp("RETAIN_UNTIL_DT", utc()).toInstant().isAfter(now)) {
                    return new Validation("NOT_EXPIRED", 0);
                }
                if (rows.getLong("EVENT_CNT") != events.size()) {
                    return new Validation("TARGET_MEMBERSHIP_MISMATCHED", 0);
                }
                String reasons = rows.getString("REASONS_CN");
                if (!reasons.isEmpty()) {
                    return new Validation(reasons, 0);
                }
                count = command.kind().equals("GROUP") ? 1 : 0;
                for (String component : List.of("EVENT", "STATE", "JOB", "ATTEMPT", "ANALYSIS", "NOTIFICATION",
                        "ACTION", "DECISION", "EXECUTION")) {
                    count = Math.addExact(count, rows.getLong(component + "_CNT"));
                }
                if (count > MAX_ROWS) {
                    return new Validation("BUNDLE_TOO_LARGE", count);
                }
            }
        }
        String eventScope = "event.TRIAGE_EVENT_SN IN (" + marks(events.size()) + ")";
        long missingEvents = number(connection, "SELECT COUNT(*) FROM CT_TRIAGE_EVENT event WHERE " + eventScope
                + " AND NOT EXISTS (SELECT 1 FROM TB_TRIAGE_REPLAY_GUARD guard WHERE guard.DOMAIN_CD='EVENT' "
                + "AND guard.IDENTITY_HASH_CN=SHA2(CONCAT('EVENT|', event.TRIAGE_SOURCE_SN, '|', "
                + "RTRIM(event.SOURCE_EVENT_ID)), 256) AND guard.TRIAGE_SOURCE_SN=event.TRIAGE_SOURCE_SN "
                + "AND guard.ORIGINAL_EVENT_SN=event.TRIAGE_EVENT_SN)", events);
        long missingDecisions = number(connection, "SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION decision "
                + "JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN=decision.TRIAGE_EVENT_SN WHERE " + eventScope
                + " AND NOT EXISTS (SELECT 1 FROM TB_TRIAGE_REPLAY_GUARD guard WHERE guard.DOMAIN_CD='DECISION' "
                + "AND guard.IDENTITY_HASH_CN=SHA2(CONCAT('DECISION|', RTRIM(decision.ACTOR_ID), '|', "
                + "decision.IDEMPOTENCY_KEY_HASH_CN),256) AND guard.TRIAGE_SOURCE_SN=event.TRIAGE_SOURCE_SN "
                + "AND guard.ORIGINAL_EVENT_SN=event.TRIAGE_EVENT_SN)", events);
        return new Validation(missingEvents + missingDecisions == 0 ? "" : "REPLAY_GUARD_MISSING_OR_MISMATCHED", count);
    }

    private static int lockChildren(Connection connection, String table, List<Long> events, int remaining)
            throws SQLException {

        String key = table.equals("TH_TRIAGE_EVENT_STATE") ? "TRIAGE_EVENT_STATE_SN"
                : table.equals("TH_TRIAGE_ACTION_DECISION") ? "TRIAGE_ACTION_DECISION_SN"
                : table.substring(3) + "_SN";
        List<Long> locked = ids(connection, "SELECT " + key + " FROM " + table + " WHERE "
                + eventPredicate(table, events.size()) + " ORDER BY " + key + " LIMIT " + (remaining + 1)
                + " FOR UPDATE", events);
        if (locked.size() > remaining) {
            throw new SQLException("BUNDLE_LIMIT", "54000");
        }
        return locked.size();
    }

    private static String eventPredicate(String table, int size) {

        String scope = "TRIAGE_EVENT_SN IN (" + marks(size) + ")";
        return table.equals("CT_TRIAGE_ANALYSIS_ATTEMPT") ? "TRIAGE_ANALYSIS_JOB_SN IN "
                + "(SELECT TRIAGE_ANALYSIS_JOB_SN FROM CT_TRIAGE_ANALYSIS_JOB WHERE " + scope + ")" : scope;
    }

    private static void requireSchema(Connection connection) throws SQLException {

        try (PreparedStatement query = prepare(connection, "SELECT version, success FROM flyway_schema_history "
                + "ORDER BY installed_rank"); ResultSet rows = query.executeQuery()) {
            int expected = 1;
            while (rows.next()) {
                if (!Integer.toString(expected++).equals(rows.getString(1)) || !rows.getBoolean(2)) {
                    throw new SQLException("UNSUPPORTED_SCHEMA", "45000");
                }
            }
            if (expected != 9) {
                throw new SQLException("UNSUPPORTED_SCHEMA", "45000");
            }
        }
    }

    private static PreparedStatement prepare(Connection connection, String query) throws SQLException {

        PreparedStatement statement = connection.prepareStatement(query);
        statement.setQueryTimeout(10);
        return statement;
    }

    private static List<Long> ids(Connection connection, String query, List<Long> values) throws SQLException {

        try (PreparedStatement statement = prepare(connection, query)) {
            bind(statement, values);
            try (ResultSet rows = statement.executeQuery()) {
                List<Long> result = new ArrayList<>();
                while (rows.next()) {
                    result.add(rows.getLong(1));
                }
                return result;
            }
        }
    }

    private static void lock(Connection connection, String query, List<Long> values) throws SQLException {

        if (ids(connection, query, values).size() != 1) {
            throw new SQLException("CONTROL_OR_TARGET_MISSING", "45000");
        }
    }

    private static void requireSingleLock(Connection connection, String query) throws SQLException {

        lock(connection, query, List.of());
    }

    private static long number(Connection connection, String query, List<Long> values) throws SQLException {

        return ids(connection, query, values).getFirst();
    }

    private static void change(Connection connection, String query, List<Long> values) throws SQLException {

        try (PreparedStatement statement = prepare(connection, query)) {
            bind(statement, values);
            statement.executeUpdate();
        }
    }

    private static void bind(PreparedStatement statement, List<Long> values) throws SQLException {

        for (int index = 0; index < values.size(); index++) {
            statement.setLong(index + 1, values.get(index));
        }
    }

    private static String marks(int count) {

        if (count < 1 || count > MAX_EVENTS) {
            throw new IllegalArgumentException("INVALID_BUNDLE_SIZE");
        }
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static void sql(Connection connection, String query) throws SQLException {

        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(10);
            statement.execute(query);
        }
    }

    private static Instant scalarTime(Connection connection) throws SQLException {

        try (PreparedStatement query = prepare(connection, "SELECT UTC_TIMESTAMP(6)");
                ResultSet rows = query.executeQuery()) {
            rows.next();
            return rows.getTimestamp(1, utc()).toInstant();
        }
    }

    private static Calendar utc() {

        return Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    }

    private static String loadSql() {

        try (var stream = RetentionCleanup.class.getResourceAsStream("retention-cleanup-check.sql")) {
            if (stream == null) {
                throw new IllegalStateException("RETENTION_CLEANUP_SQL_MISSING");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("RETENTION_CLEANUP_SQL_UNAVAILABLE", exception);
        }
    }

    static Command parse(String[] args) {

        if (args.length == 0) {
            return null;
        }
        int start = args[0].equals("--apply") ? 1 : 0;
        if (args.length != start + 4 || !args[start].equals("--kind") || !args[start + 2].equals("--id")
                || !args[start + 3].matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("EXPLICIT_TARGET_REQUIRED");
        }
        return new Command(start == 1, args[start + 1], Long.parseLong(args[start + 3]));
    }

    public record Command(boolean apply, String kind, long id) {

        public Command {

            if (!List.of("GROUP", "LEGACY").contains(kind) || id <= 0) {
                throw new IllegalArgumentException("INVALID_CLEANUP_TARGET");
            }
        }
    }

    public record Result(String status, String reason, int events, long rows) {
    }

    private record Validation(String reason, long rows) {
    }
}
