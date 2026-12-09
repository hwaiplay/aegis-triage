package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageNotificationPersistence.Claim;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 외부 문자열은 plain_text로만, 원문 진단과 전체 액션 인자는 전송하지 않음. */
@Component
@Profile("db")
final class TriageNotificationRenderer {

    private final JsonMapper json = JsonMapper.builder().build();
    private final SensitiveDataMasker masker = new SensitiveDataMasker();
    private final TriageApprovalSnapshot snapshots;
    private final TriageAiSettings ai;
    private final TriageNotificationSettings settings;

    TriageNotificationRenderer(TriageApprovalSnapshot snapshots, TriageAiSettings ai,
            TriageNotificationSettings settings) {

        this.snapshots = snapshots;
        this.ai = ai;
        this.settings = settings;
    }

    String render(Claim claim) {

        if (claim.payloadJson() != null) {
            String frozen = claim.payloadJson();
            if (!io.aegistriage.triage.TriageNotificationPersistence.hash(frozen).equals(claim.payloadHash())
                    || frozen.getBytes(StandardCharsets.UTF_8).length > 16384
                    || !masker.mask(masker.mask(frozen, ai.apiKey()), settings.webhookUrl()).equals(frozen)) {
                throw new InvalidMessage();
            }
            return frozen;
        }
        var message = claim.message();
        boolean fallback = message.kind().equals("FALLBACK");
        String heading = fallback ? "폴백 완료 / 수동 점검 필요" : "분석 결과 알림";
        StringBuilder text = new StringBuilder("[aegis-triage] " + heading + "\n");
        text.append("알림 준비 시점 상태: ").append(message.eventStatus()).append(" | 폴백: ")
                .append(fallback ? "예" : "아니오").append('\n');
        text.append("서비스 / 환경: ").append(safe(message.service(), 120)).append(" / ")
                .append(safe(message.environment(), 32)).append('\n');
        text.append("발생 시각: ").append(message.occurredAt()).append('\n');
        if (fallback) {
            text.append("AI_DISABLED".equals(message.reasonCode())
                    ? "장애 요약: AI 분석 비활성 상태에서 오류를 접수했습니다. 수동 점검이 필요합니다.\n"
                    : "장애 요약: 자동 분석을 완료하지 못했습니다. 수동 점검이 필요합니다.\n");
            text.append("폴백 사유: ").append(safe(reason(message.reasonCode()), 64)).append('\n');
            text.append("승인 대상 액션: 없음 | 자동 후속 실행: 없음\n");
        } else {
            JsonNode action = snapshots.safeView(message.actionJson(), message.actionHash(), ai.apiKey());
            if (action == null || message.actionId() == null
                    || !snapshots.matches(new Candidate(claim.eventId(), message.analysisId(),
                        message.analysisVersion(), message.resultJson(), message.contextJson(), message.configJson()),
                        message.actionJson(), message.actionHash(), ai.apiKey())) {
                throw new InvalidMessage();
            }
            JsonNode result = json.readTree(message.resultJson());
            text.append("장애 요약: ").append(safe(result.path("summary").stringValue(), 256)).append('\n');
            text.append("심각도: ").append(safe(result.path("severity").stringValue(), 16))
                    .append(" | 신뢰도: ").append(result.path("confidence").asText())
                    .append(" (모델 추정, 승인 근거 아님)\n");
            text.append("원인 추정: ").append(safe(result.path("rootCause").stringValue(), 700)).append('\n');
            text.append("고정 액션: ").append(message.actionId()).append(" / 버전 ")
                    .append(message.actionVersion()).append(" | 제안: CREATE_ISSUE\n");
            if (snapshots.reviewOnly(action)) {
                text.append("수동 검토 전용 (ACTION_REVIEW_ONLY) | 승인·외부 실행 불가, 반려 가능\n");
            } else {
                text.append("알림 준비 시점 대상 허용: ")
                        .append(ai.snapshot().targets().contains(action.path("targetRef").stringValue())
                            ? "예 (승인 권한·상태는 별도 확인)" : "아니오 (TARGET_NOT_ALLOWED)").append('\n');
            }
        }
        text.append("발생 횟수: 총 ").append(message.occurrenceCount()).append("회 (전송 준비 시점)\n");
        text.append("이벤트: ").append(claim.eventId()).append(" / 버전 ").append(message.eventVersion()).append('\n');
        text.append("분석: ").append(message.analysisId()).append(" / 버전 ")
                .append(message.analysisVersion()).append('\n');
        text.append("조회: GET /api/v1/triage/events/").append(claim.eventId())
                .append(" (운영자 인증 필요)\n최신 상태를 조회하세요. 메시지 열람은 승인이 아닙니다.");
        return payload("[aegis-triage] 이벤트 " + claim.eventId() + " 알림", safe(text.toString(), 2900));
    }

    static String payload(String title, String text) {

        JsonMapper json = JsonMapper.builder().build();
        var payload = json.createObjectNode().put("text", title).put("unfurl_links", false).put("unfurl_media", false);
        payload.putArray("blocks").addObject().put("type", "section")
                .putObject("text").put("type", "plain_text").put("text", text).put("emoji", false);
        String serialized = json.writeValueAsString(payload);
        if (serialized.getBytes(StandardCharsets.UTF_8).length > 16384) {
            throw new InvalidMessage();
        }
        return serialized;
    }

    private String safe(String value, int maximum) {

        String masked = masker.mask(masker.mask(value, ai.apiKey()), settings.webhookUrl());
        // plain_text 외에도 토큰을 무력화해 다른 클라이언트의 자동 링크/멘션을 방어.
        masked = masked.replace('<', '‹').replace('>', '›').replace('@', '＠')
                .replaceAll("(?i)https?://[^\\s‹›]+", "[외부 주소 생략]");
        return masked.codePointCount(0, masked.length()) <= maximum ? masked
                : masked.substring(0, masked.offsetByCodePoints(0, maximum));
    }

    private String reason(String value) {

        return value != null && value.matches("[A-Z_]{1,64}") ? value : "ANALYSIS_UNAVAILABLE";
    }

    static final class InvalidMessage extends RuntimeException {

        InvalidMessage() {

            super("STORED_NOTIFICATION_INVALID", null, false, false);
        }
    }
}
