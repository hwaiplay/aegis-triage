package io.aegistriage.triage.web;

import java.time.Clock;
import java.time.Duration;

/** DB/스케줄러 없이 명시적으로 실행하는 고정 연결 검사 한건. 자동 재시도 없음. */
public final class SlackConnectionCheck {

    private SlackConnectionCheck() {
    }

    public static void main(String[] arguments) {

        try {
            if (arguments.length != 0) {
                throw new IllegalArgumentException("No arguments supported");
            }
            var settings = new TriageNotificationSettings(true, System.getenv("AEGIS_SLACK_WEBHOOK_URL"),
                    Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(1));
            Clock clock = Clock.systemUTC();
            try (var slack = new SlackIncomingWebhook(settings, clock)) {
                var outcome = slack.send(TriageNotificationRenderer.payload("[aegis-triage] Slack 연결 테스트",
                        "[aegis-triage] Slack 연결 테스트\n고정 연결 확인 메시지입니다. 운영 데이터와 승인 동작은 없습니다."),
                        clock.instant().plusSeconds(10));
                System.out.println("Slack connection check: " + outcome.kind() + " / " + outcome.reasonCode());
                if (outcome.kind() != SlackIncomingWebhook.Kind.SENT) {
                    System.exit(1);
                }
            }
        } catch (RuntimeException exception) {
            System.err.println("Slack connection check: CONFIGURATION_OR_TRANSPORT_FAILURE");
            System.exit(1);
        }
    }
}
