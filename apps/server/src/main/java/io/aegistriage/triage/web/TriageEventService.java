package io.aegistriage.triage.web;

import io.aegistriage.triage.EventIdOrigin;
import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageAnalysisPersistence.StoredAnalysis;
import io.aegistriage.triage.TriageApprovalPersistence;
import io.aegistriage.triage.TriageApprovalPersistence.StoredAction;
import io.aegistriage.triage.TriageApprovalPersistence.StoredNotification;
import io.aegistriage.triage.TriageEvent;
import io.aegistriage.triage.TriageEventRepository;
import io.aegistriage.triage.TriageEventState;
import io.aegistriage.triage.TriageEventStateRepository;
import io.aegistriage.triage.TriageFingerprint;
import io.aegistriage.triage.TriageFingerprintRepository;
import io.aegistriage.triage.TriageReplayGuard;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import io.aegistriage.triage.TriageStatus;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@Profile("db")
class TriageEventService {

    private final TriageSourceRepository sources;
    private final TriageEventRepository events;
    private final TriageEventStateRepository states;
    private final TriageFingerprintRepository fingerprints;
    private final EntityManager entityManager;
    private final WebhookPayload payloads;
    private final Clock clock;
    private final TriageInputLimits limits;
    private final TriageAnalysisPersistence analyses;
    private final TriageApprovalPersistence approvals;
    private final TriageApprovalSnapshot snapshots;
    private final TriageAiSettings aiSettings;

    TriageEventService(TriageSourceRepository sources, TriageEventRepository events,
            TriageEventStateRepository states, TriageFingerprintRepository fingerprints,
            EntityManager entityManager, WebhookPayload payloads, Clock clock, TriageInputLimits limits,
            TriageAnalysisPersistence analyses, TriageApprovalPersistence approvals,
            TriageApprovalSnapshot snapshots, TriageAiSettings aiSettings) {

        this.sources = sources;
        this.events = events;
        this.states = states;
        this.fingerprints = fingerprints;
        this.entityManager = entityManager;
        this.payloads = payloads;
        this.clock = clock;
        this.limits = limits;
        this.analyses = analyses;
        this.approvals = approvals;
        this.snapshots = snapshots;
        this.aiSettings = aiSettings;
    }

    @Transactional
    public Receipt receive(WebhookPayload.Prepared input, long sourceId, String keyHash) {

        TriageSource source = sources.findLockedById(sourceId)
                .orElseThrow(() -> new ApiFailure(ApiFailure.Reason.UNAUTHORIZED));
        if (!source.acceptsWebhook(keyHash) || !source.getSourceCode().equals(input.source())
                || !source.getServiceName().equals(input.service())
                || !source.getEnvironmentCode().equals(input.environment())) {
            throw new ApiFailure(ApiFailure.Reason.UNAUTHORIZED);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var existing = events.findBySource_IdAndSourceEventId(sourceId, input.sourceEventId());
        if (existing.isPresent()) {
            TriageEvent event = existing.get();
            TriageFingerprint group = groupOf(event);
            if (!retention(event, group).isAfter(now)) {
                throw new ApiFailure(ApiFailure.Reason.NOT_FOUND);
            }
            String digest = input.digests().get(event.getPayloadHashVersion());
            if (digest == null) {
                throw new ApiFailure(ApiFailure.Reason.UNAVAILABLE);
            }
            if (!MessageDigest.isEqual(digest.getBytes(StandardCharsets.US_ASCII),
                    event.getPayloadHash().getBytes(StandardCharsets.US_ASCII))) {
                throw new ApiFailure(ApiFailure.Reason.CONFLICT);
            }
            return receipt(event, group, true);
        }
        if (TriageReplayGuard.exists(entityManager, "EVENT",
                TriageReplayGuard.eventHash(sourceId, input.sourceEventId()))) {
            throw new ApiFailure(ApiFailure.Reason.NOT_FOUND);
        }
        ApiFailure.require(!input.occurredAt().isBefore(now.minus(limits.maxEventAge()))
                && !input.occurredAt().isAfter(now.plus(limits.futureTolerance())));
        List<TriageFingerprint> active = fingerprints.findUnexpired(sourceId, FingerprintV1.VERSION,
                input.fingerprint(), now, PageRequest.of(0, 2));
        if (active.size() > 1) {
            throw new ApiFailure(ApiFailure.Reason.UNAVAILABLE);
        }
        boolean duplicate = !active.isEmpty();
        TriageFingerprint group = duplicate ? active.getFirst()
                : fingerprints.save(TriageFingerprint.open(sourceId, FingerprintV1.VERSION, input.fingerprint(), now));
        if (duplicate && (!group.isActiveAt(now) || group.getRepresentativeId() == null
                || group.getOccurrenceCount() == Long.MAX_VALUE)) {
            throw new ApiFailure(ApiFailure.Reason.UNAVAILABLE);
        }
        TriageEvent event = TriageEvent.receive(source, input.sourceEventId(), input.origin(),
                input.eventType(), input.httpStatus(), input.digests().get(input.hashVersion()),
                input.hashVersion(), input.occurredAt(), duplicate ? input.duplicateJson() : input.sanitizedJson(),
                input.truncated() || (duplicate && !input.sanitizedJson().equals(input.duplicateJson())), now);
        event.connectBeforeReceipt(group);
        events.save(event);
        TriageReplayGuard.reserve(entityManager, "EVENT",
                TriageReplayGuard.eventHash(sourceId, input.sourceEventId()), sourceId, event.getId(), now);
        states.save(TriageEventState.received(event));
        if (duplicate) {
            group.recordOccurrence(now);
            event.markDuplicated(now);
        } else {
            group.connectRepresentative(event);
        }
        // 응답/감사에 실제 @Version을 사용하고 대표 연결 실패도 응답 전에 검증.
        entityManager.flush();
        if (group.getRepresentativeId() == null) {
            throw new ApiFailure(ApiFailure.Reason.UNAVAILABLE);
        }
        if (duplicate) {
            states.save(TriageEventState.duplicated(event, now));
        } else {
            analyses.enqueue(event);
        }
        return receipt(event, group, false);
    }

    @Transactional(readOnly = true)
    public EventView find(long eventId) {

        TriageEvent event = events.findVisible(eventId, clock.instant())
                .orElseThrow(() -> new ApiFailure(ApiFailure.Reason.NOT_FOUND));
        var pending = approvals.views(List.of(eventId));
        return view(event, groupOf(event), analyses.results(List.of(eventId)).get(eventId),
                pending.actions().get(eventId), pending.notifications().get(eventId), pending.executions().get(eventId),
                snapshots.bindingRegistered());
    }

    @Transactional(readOnly = true)
    public EventPage list(TriageStatus status, int size, Long beforeEventId) {

        ApiFailure.require(size >= 1 && size <= 100 && (beforeEventId == null || beforeEventId > 0));
        List<TriageEvent> found = events.findVisiblePage(status, beforeEventId, clock.instant(),
                PageRequest.of(0, size + 1));
        boolean hasNext = found.size() > size;
        List<TriageEvent> page = found.stream().limit(size).toList();
        Collection<Long> ids = page.stream().map(TriageEvent::getFingerprintId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, TriageFingerprint> groups = ids.isEmpty() ? Map.of()
                : fingerprints.findByIdIn(ids).stream()
                    .collect(Collectors.toMap(TriageFingerprint::getId, Function.identity()));
        Map<Long, StoredAnalysis> results = analyses.results(page.stream().map(TriageEvent::getId).toList());
        var pending = approvals.views(page.stream().map(TriageEvent::getId).toList());
        boolean bindingRegistered = snapshots.bindingRegistered();
        List<EventView> items = page.stream().map(event -> {
            TriageFingerprint group = event.getFingerprintId() == null ? null : groups.get(event.getFingerprintId());
            if (event.getFingerprintId() != null && group == null) {
                throw new ApiFailure(ApiFailure.Reason.UNAVAILABLE);
            }
            return view(event, group, results.get(event.getId()), pending.actions().get(event.getId()),
                    pending.notifications().get(event.getId()), pending.executions().get(event.getId()),
                    bindingRegistered);
        }).toList();
        return new EventPage(items, hasNext ? items.getLast().eventId() : null, hasNext);
    }

    private TriageFingerprint groupOf(TriageEvent event) {

        return event.getFingerprintId() == null ? null : fingerprints.findById(event.getFingerprintId())
                .orElseThrow(() -> new ApiFailure(ApiFailure.Reason.UNAVAILABLE));
    }

    private Instant retention(TriageEvent event, TriageFingerprint group) {

        return group == null ? event.getRetainUntil() : group.getRetainUntil();
    }

    private Long representative(TriageEvent event, TriageFingerprint group) {

        return event.getStatus() == TriageStatus.DUPLICATED && group != null ? group.getRepresentativeId() : null;
    }

    private Receipt receipt(TriageEvent event, TriageFingerprint group, boolean replayed) {

        return new Receipt(event.getId(), event.getSourceEventId(), event.getIdOrigin(), event.getStatus(),
                event.getVersion(), representative(event, group), replayed, event.getReceivedAt(),
                group == null ? null : group.getOccurrenceCount());
    }

    private EventView view(TriageEvent event, TriageFingerprint group, StoredAnalysis analysis,
            StoredAction action, StoredNotification notification,
            io.aegistriage.triage.TriageExecutionPersistence.View execution, boolean bindingRegistered) {

        return new EventView(event.getId(), event.getSourceEventId(), event.getIdOrigin(), event.getStatus(),
                event.getVersion(), event.getOccurredAt(), event.getReceivedAt(), retention(event, group),
                event.isTruncated(), payloads.safeStored(event.getSanitizedPayload()),
                representative(event, group), group == null ? null : group.getOccurrenceCount(),
                analysis == null ? null : new AnalysisView(analysis.id(), analysis.version(), analysis.kind(),
                        payloads.safeStored(analysis.resultJson()), analysis.reason(),
                        payloads.safeStored(analysis.provenanceJson())),
                actionView(event, group, action, execution, bindingRegistered),
                notification == null ? null : new NotificationView(notification.id(), notification.kind(),
                        notification.status(), notification.target(), notification.retainUntil(),
                        notification.attemptCount(), notification.errorCode(), notification.sentAt(),
                        notification.nextAttemptAt(), notification.version()));
    }

    private ActionView actionView(TriageEvent event, TriageFingerprint group, StoredAction action,
            io.aegistriage.triage.TriageExecutionPersistence.View execution, boolean bindingRegistered) {

        if (action == null) {
            return null;
        }
        JsonNode fixed = snapshots.safeView(action.snapshotJson(), action.hash(), aiSettings.apiKey());
        String blocked = null;
        if (fixed == null) {
            blocked = "STORED_ACTION_INVALID";
        } else if (!event.getSource().isEnabled() || event.getSource().getDisabledAt() != null) {
            blocked = "SOURCE_DISABLED";
        } else if (!retention(event, group).isAfter(clock.instant())) {
            blocked = "EVENT_EXPIRED";
        } else if (!aiSettings.snapshot().targets().contains(fixed.path("targetRef").stringValue())) {
            blocked = "TARGET_NOT_ALLOWED";
        } else if (snapshots.reviewOnly(fixed)) {
            blocked = "ACTION_REVIEW_ONLY";
        } else if (fixed.has("snapshotVersion") && !snapshots.executable(fixed, bindingRegistered)) {
            blocked = "TARGET_BINDING_REVOKED";
        }
        return new ActionView(action.id(), action.version(), action.analysisId(), action.analysisVersion(),
                fixed, action.hash(), action.executionStatus(), blocked, retention(event, group), execution);
    }

    record Receipt(long eventId, String sourceEventId, EventIdOrigin eventIdOrigin, TriageStatus status,
            long version, Long duplicateOfEventId, boolean replayed, Instant receivedAt, Long occurrenceCount) {
    }

    record EventView(long eventId, String sourceEventId, EventIdOrigin eventIdOrigin, TriageStatus status,
            long version, Instant occurredAt, Instant receivedAt, Instant retainUntil, boolean truncated,
            JsonNode payload, Long duplicateOfEventId, Long occurrenceCount,
            AnalysisView analysis, ActionView action, NotificationView notification) {
    }

    record AnalysisView(long analysisId, long analysisVersion, String kind, JsonNode result,
            String fallbackReasonCode, JsonNode provenance) {
    }

    record ActionView(long actionId, long actionVersion, long analysisId, long analysisVersion,
            JsonNode proposal, String actionHash, String executionStatus, String blockReason, Instant retainUntil,
            io.aegistriage.triage.TriageExecutionPersistence.View execution) {
    }

    record NotificationView(long notificationId, String kind, String status, String targetRef, Instant retainUntil,
            int attemptCount, String errorCode, Instant sentAt, Instant nextAttemptAt, long version) {
    }

    record EventPage(List<EventView> items, Long nextCursor, boolean hasNext) {
    }
}
