package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("db")
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class TriageAccessFilter extends OncePerRequestFilter {

    static final String KEY = "X-Aegis-Webhook-Key";
    static final String CREDENTIALS = "triageWebhookCredentials";
    private final TriageSourceRepository sources;
    private final TriageApiSettings settings;
    private final TriageDecisionSettings decisions;
    private final JsonMapper mapper = JsonMapper.builder().build();

    TriageAccessFilter(TriageSourceRepository sources, TriageApiSettings settings, TriageDecisionSettings decisions) {

        this.sources = sources;
        this.settings = settings;
        this.decisions = decisions;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {

        return !request.getServletPath().startsWith("/api/v1/triage");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        request.setAttribute(ApiProblems.REQUEST_ID, UUID.randomUUID().toString());
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        try {
            if ("POST".equals(request.getMethod())
                    && "/api/v1/triage/events".equals(request.getServletPath())) {
                String key = oneHeader(request, KEY);
                if (key == null || !key.matches("[a-f0-9]{64}")) {
                    throw new ApiFailure(ApiFailure.Reason.UNAUTHORIZED);
                }
                String hash = TriageApiSettings.sha256(key);
                TriageSource source = sources.findByApiKeyHash(hash)
                        .filter(TriageSource::isEnabled)
                        .orElseThrow(() -> new ApiFailure(ApiFailure.Reason.UNAUTHORIZED));
                request.setAttribute(CREDENTIALS, new Credentials(source.getId(), hash, key,
                        source.getSourceCode(), source.getServiceName(), source.getEnvironmentCode()));
            } else {
                String authorization = oneHeader(request, "Authorization");
                if (authorization == null || !authorization.matches("Bearer [A-Za-z0-9_-]{32,128}")
                        || !settings.operatorMatches(authorization.substring(7))) {
                    throw new ApiFailure(ApiFailure.Reason.UNAUTHORIZED);
                }
                if ("POST".equals(request.getMethod()) && request.getServletPath()
                        .matches("/api/v1/triage/events/[^/]+/(approvals|rejections)")
                        && !decisions.enabled()) {
                    throw new ApiFailure(ApiFailure.Reason.FORBIDDEN);
                }
            }
        } catch (ApiFailure exception) {
            reject(response, exception.reason, request);
            return;
        } catch (DataAccessException exception) {
            reject(response, ApiFailure.Reason.UNAVAILABLE, request);
            return;
        }
        chain.doFilter(request, response);
    }

    static String oneHeader(HttpServletRequest request, String name) {

        var values = Collections.list(request.getHeaders(name));
        if (values.isEmpty()) {
            return null;
        }
        if (values.size() != 1) {
            throw new ApiFailure(ApiFailure.Reason.UNAUTHORIZED);
        }
        return values.getFirst();
    }

    private void reject(HttpServletResponse response, ApiFailure.Reason reason, HttpServletRequest request)
            throws IOException {

        response.setStatus(reason.status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        var problem = ApiProblems.problem(reason, request.getAttribute(ApiProblems.REQUEST_ID));
        mapper.writeValue(response.getOutputStream(), java.util.Map.of(
                "type", problem.getType(), "title", problem.getTitle(), "status", problem.getStatus(),
                "detail", problem.getDetail(), "instance", problem.getInstance(),
                "code", reason.code, "requestId", problem.getProperties().get("requestId")));
    }

    static final class Credentials {

        final long sourceId;
        final String keyHash;
        final String rawKey;
        final String sourceCode;
        final String serviceName;
        final String environmentCode;

        Credentials(long sourceId, String keyHash, String rawKey,
                String sourceCode, String serviceName, String environmentCode) {

            this.sourceId = sourceId;
            this.keyHash = keyHash;
            this.rawKey = rawKey;
            this.sourceCode = sourceCode;
            this.serviceName = serviceName;
            this.environmentCode = environmentCode;
        }
    }
}
