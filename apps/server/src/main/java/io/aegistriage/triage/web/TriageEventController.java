package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageStatus;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("db")
@RequestMapping("/api/v1/triage/events")
class TriageEventController {

    private static final Logger LOG = LoggerFactory.getLogger(TriageEventController.class);
    private final WebhookPayload payloads;
    private final TriageEventService service;
    private final TriageInputLimits limits;

    TriageEventController(WebhookPayload payloads, TriageEventService service, TriageInputLimits limits) {

        this.payloads = payloads;
        this.service = service;
        this.limits = limits;
    }

    @PostMapping
    ResponseEntity<TriageEventService.Receipt> receive(HttpServletRequest request,
            @RequestAttribute(name = TriageAccessFilter.CREDENTIALS) TriageAccessFilter.Credentials credentials)
            throws IOException {

        verifyContentType(request);
        if (request.getContentLengthLong() > limits.bodySize().toBytes()) {
            throw new ApiFailure(ApiFailure.Reason.TOO_LARGE);
        }
        byte[] bytes = request.getInputStream().readNBytes((int) limits.bodySize().toBytes() + 1);
        var idempotency = Collections.list(request.getHeaders("Idempotency-Key"));
        ApiFailure.require(idempotency.size() <= 1 && request.getParameterMap().isEmpty());
        var input = payloads.parse(bytes, idempotency.isEmpty() ? null : idempotency.getFirst(), credentials);
        var receipt = service.receive(input, credentials.sourceId, credentials.keyHash);
        LOG.info("triage requestId={} eventId={} replayed={}",
                request.getAttribute(ApiProblems.REQUEST_ID), receipt.eventId(), receipt.replayed());
        return ResponseEntity.status(receipt.replayed() || receipt.status() == TriageStatus.DUPLICATED ? 200 : 202)
                .location(URI.create("/api/v1/triage/events/" + receipt.eventId())).body(receipt);
    }

    @GetMapping("/{eventId}")
    TriageEventService.EventView find(@PathVariable long eventId, HttpServletRequest request) {

        ApiFailure.require(eventId > 0 && request.getParameterMap().isEmpty());
        return service.find(eventId);
    }

    @GetMapping
    TriageEventService.EventPage list(@RequestParam(required = false) TriageStatus status,
            @RequestParam(defaultValue = "20") int size, @RequestParam(required = false) Long beforeEventId,
            HttpServletRequest request) {

        Set<String> allowed = Set.of("status", "size", "beforeEventId");
        ApiFailure.require(request.getParameterMap().entrySet().stream()
                .allMatch(entry -> allowed.contains(entry.getKey()) && entry.getValue().length == 1));
        return service.list(status, size, beforeEventId);
    }

    private void verifyContentType(HttpServletRequest request) {

        try {
            MediaType type = MediaType.parseMediaType(request.getContentType() == null ? "" : request.getContentType());
            var encoding = Collections.list(request.getHeaders("Content-Encoding"));
            if (!"application".equalsIgnoreCase(type.getType()) || !"json".equalsIgnoreCase(type.getSubtype())
                    || (type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset()))
                    || encoding.size() > 1
                    || (!encoding.isEmpty() && !"identity".equalsIgnoreCase(encoding.getFirst()))) {
                throw new ApiFailure(ApiFailure.Reason.MEDIA);
            }
        } catch (IllegalArgumentException exception) {
            throw new ApiFailure(ApiFailure.Reason.MEDIA);
        }
    }
}
