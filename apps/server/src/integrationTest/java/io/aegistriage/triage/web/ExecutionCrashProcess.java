package io.aegistriage.triage.web;

import io.aegistriage.AegisTriageApplication;
import io.aegistriage.triage.TriageExecutionPersistence;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.MapPropertySource;

/** 격리 DB의 실행 허가 커밋 직후 프로세스 소멸. 외부 네트워크 생성 없음. */
public final class ExecutionCrashProcess {

    private static Instant instant;

    private ExecutionCrashProcess() {
    }

    public static void main(String[] arguments) {

        String url = System.getenv("AEGIS_TEST_DB_URL");
        if (arguments.length != 2 || url == null
                || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-f0-9]{10}\\?.*")) {
            System.exit(2);
        }
        instant = Instant.parse(arguments[1]);
        Map<String, Object> properties = new HashMap<>();
        properties.put("aegis.decision.enabled", false);
        properties.put("aegis.execution.enabled", false);
        properties.put("aegis.ai.enabled", false);
        properties.put("aegis.approval.enabled", false);
        properties.put("aegis.notification.enabled", false);
        properties.put("aegis.triage.operator-token-hash", "b".repeat(64));
        properties.put("aegis.triage.active-key-id", "k1");
        properties.put("aegis.triage.payload-keys.k1", "c".repeat(64));
        properties.put("spring.datasource.url", url);
        properties.put("spring.datasource.username", System.getenv("AEGIS_TEST_DB_USERNAME"));
        properties.put("spring.datasource.password", System.getenv("AEGIS_TEST_DB_PASSWORD"));
        properties.put("server.port", 0);
        try (var context = new SpringApplicationBuilder(AegisTriageApplication.class, CrashClock.class).profiles("db")
                .initializers(application -> application.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("isolated-execution-crash", properties))).run()) {
            var store = context.getBean(TriageExecutionPersistence.class);
            var permit = store.claim(Long.parseLong(arguments[0]),
                    new TriageExecutionPersistence.Authority("operator", true, Set.of("T5BC_TEST")),
                    Duration.ofSeconds(30), 10, ignored -> true);
            if (permit == null) {
                System.exit(3);
            }
            Runtime.getRuntime().halt(0);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CrashClock {

        @Bean
        @Primary
        Clock executionCrashClock() {

            return Clock.fixed(instant, ZoneOffset.UTC);
        }
    }
}
