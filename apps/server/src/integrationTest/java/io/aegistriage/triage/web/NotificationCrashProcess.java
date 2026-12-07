package io.aegistriage.triage.web;

import io.aegistriage.AegisTriageApplication;
import io.aegistriage.triage.TriageNotificationPersistence;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.MapPropertySource;

/** 격리 DB에서 SEND_STARTED 커밋 직후 프로세스 소멸을 검증하는 합성 전용 자식 JVM. */
public final class NotificationCrashProcess {

    private NotificationCrashProcess() {
    }

    public static void main(String[] arguments) {

        String url = System.getenv("AEGIS_TEST_DB_URL");
        if (arguments.length != 1 || url == null
                || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-f0-9]{10}\\?.*")) {
            System.exit(2);
        }
        Map<String, Object> properties = new HashMap<>();
        properties.put("aegis.decision.enabled", false);
        properties.put("aegis.ai.enabled", false);
        properties.put("aegis.approval.enabled", false);
        properties.put("aegis.notification.enabled", false);
        properties.put("aegis.notification.webhook-url", "");
        properties.put("aegis.triage.operator-token-hash", "b".repeat(64));
        properties.put("aegis.triage.active-key-id", "k1");
        properties.put("aegis.triage.payload-keys.k1", "c".repeat(64));
        properties.put("spring.datasource.url", url);
        properties.put("spring.datasource.username", System.getenv("AEGIS_TEST_DB_USERNAME"));
        properties.put("spring.datasource.password", System.getenv("AEGIS_TEST_DB_PASSWORD"));
        properties.put("server.port", 0);
        try (var context = new SpringApplicationBuilder(AegisTriageApplication.class).profiles("db")
                .initializers(application -> application.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("isolated-notification-crash", properties))).run()) {
            var store = context.getBean(TriageNotificationPersistence.class);
            var claim = store.claim(Long.parseLong(arguments[0]), Duration.ofSeconds(30));
            if (claim == null) {
                System.exit(3);
            }
            String payload = TriageNotificationRenderer.payload("Synthetic crash recovery", "Synthetic test only");
            if (store.authorize(store.freeze(claim, payload)) == null) {
                System.exit(4);
            }
            // 정상 close/결과 확정 없이 강제 종료. 새 프로세스는 UNKNOWN으로만 복구해야 함.
            Runtime.getRuntime().halt(0);
        }
    }
}
