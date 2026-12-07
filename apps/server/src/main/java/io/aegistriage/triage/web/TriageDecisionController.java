package io.aegistriage.triage.web;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("db")
@RequestMapping("/api/v1/triage/events")
class TriageDecisionController {

    private final TriageDecisionService service;
    private final TriageDecisionPayload payloads;

    TriageDecisionController(TriageDecisionService service, TriageDecisionPayload payloads) {

        this.service = service;
        this.payloads = payloads;
    }

    @PostMapping("/{eventId}/approvals")
    ResponseEntity<DecisionView> approve(@PathVariable long eventId, HttpServletRequest request) throws IOException {

        return decide(eventId, true, request);
    }

    @PostMapping("/{eventId}/rejections")
    ResponseEntity<DecisionView> reject(@PathVariable long eventId, HttpServletRequest request) throws IOException {

        return decide(eventId, false, request);
    }

    private ResponseEntity<DecisionView> decide(long eventId, boolean approve, HttpServletRequest request)
            throws IOException {

        ApiFailure.require(eventId > 0);
        // 역할과 출처 권한을 본문·키 검증보다 먼저 확인.
        service.authorize(eventId);
        TriageEventController.verifyContentType(request);
        if (request.getContentLengthLong() > TriageDecisionPayload.MAX_BYTES) {
            throw new ApiFailure(ApiFailure.Reason.TOO_LARGE);
        }
        var keys = Collections.list(request.getHeaders("Idempotency-Key"));
        ApiFailure.require(keys.size() == 1 && request.getParameterMap().isEmpty());
        byte[] bytes = request.getInputStream().readNBytes(TriageDecisionPayload.MAX_BYTES + 1);
        String token = request.getHeader("Authorization").substring(7);
        var receipt = service.decide(payloads.parse(bytes, keys.getFirst(), eventId, approve, token));
        return ResponseEntity.status(approve && !receipt.replayed() ? 202 : 200).body(new DecisionView(
                receipt.eventId(), receipt.status(), receipt.version(), receipt.analysisVersion(),
                new Action(receipt.actionId(), receipt.actionVersion(), receipt.executionStatus()),
                receipt.decisionId(), receipt.decidedAt()));
    }

    record DecisionView(long eventId, String status, long version, long analysisVersion,
            Action action, long decisionId, Instant decidedAt) {
    }

    record Action(long actionId, long actionVersion, String executionStatus) {
    }
}
