package io.aegistriage.triage.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("aegis.triage")
public final class TriageApiSettings {

    @NotBlank
    private final String operatorTokenHash;
    @NotBlank
    private final String activeKeyId;
    @NotEmpty
    private final Map<String, String> payloadKeys;
    private final Set<String> allowedRoutes;

    public TriageApiSettings(String operatorTokenHash, String activeKeyId,
            Map<String, String> payloadKeys, Set<String> allowedRoutes) {

        if (operatorTokenHash == null || !operatorTokenHash.matches("[a-f0-9]{64}")
                || activeKeyId == null || !activeKeyId.matches("[a-z0-9]{1,8}")
                || payloadKeys == null || payloadKeys.isEmpty() || payloadKeys.size() > 8
                || !payloadKeys.containsKey(activeKeyId)
                || payloadKeys.entrySet().stream().anyMatch(entry ->
                    !entry.getKey().matches("[a-z0-9]{1,8}") || !entry.getValue().matches("[a-f0-9]{64}"))) {
            throw new IllegalStateException("Missing or invalid triage authentication configuration");
        }
        this.operatorTokenHash = operatorTokenHash;
        this.activeKeyId = activeKeyId;
        this.payloadKeys = Map.copyOf(payloadKeys);
        this.allowedRoutes = allowedRoutes == null ? Set.of() : Set.copyOf(allowedRoutes);
        if (this.allowedRoutes.stream().anyMatch(route ->
                route.length() > 256 || !route.matches("/[A-Za-z0-9_/{}/.:-]*")
                || route.contains("..") || route.contains("//"))) {
            throw new IllegalStateException("Invalid triage route configuration");
        }
    }

    boolean operatorMatches(String token) {

        return MessageDigest.isEqual(operatorTokenHash.getBytes(StandardCharsets.US_ASCII),
                sha256(token).getBytes(StandardCharsets.US_ASCII));
    }

    String activeHashVersion() {

        return "json1_" + activeKeyId;
    }

    Map<String, String> payloadKeys() {

        return payloadKeys;
    }

    boolean allowsRoute(String route) {

        return allowedRoutes.contains(route);
    }

    Set<String> allowedRoutes() {

        return allowedRoutes;
    }

    public static String sha256(String value) {

        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
