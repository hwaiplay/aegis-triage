package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class FingerprintV1Tests {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final FingerprintV1 normalizer = new FingerprintV1(
            new TriageFingerprintSettings(List.of("org.our.sadari", "io.aegistriage"), Duration.ofSeconds(600)));

    @Test
    void normalizesDynamicValuesButPreservesHttpAndErrorCodes() {

        ObjectNode first = error("lookup id=123 requestId=req-first traceId=11111111111111111111111111111111 "
                + "uuid=12345678-1234-1234-1234-123456789abc instance@1a2b3c "
                + "2026-12-06T00:00:00Z /orders/123?q=first&size=30 elapsed 123 "
                + "HTTP 500 errorCode=1045", "at org.our.sadari.OrderService.load(OrderService.java:123)");
        ObjectNode second = error("lookup id=987 requestId=req-other traceId=22222222222222222222222222222222 "
                + "uuid=abcdefab-abcd-abcd-abcd-abcdefabcdef instance@9f8e7d "
                + "2026-12-07T09:30:59.123+09:00 /orders/987?q=other&size=99 elapsed 456 "
                + "HTTP 500 errorCode=1045", "at org.our.sadari.OrderService.load(OrderService.java:987)");
        assertThat(hash(first)).isEqualTo(hash(second)).matches("[a-f0-9]{64}");
        ((ObjectNode) second.get("exception")).put("message",
                second.at("/exception/message").stringValue().replace("errorCode=1045", "errorCode=1044"));
        assertThat(hash(first)).isNotEqualTo(hash(second));
        assertThat(FingerprintV1.VERSION).isEqualTo("fp1");
        first = error("{\"requestId\":\"first\",\"url\":\"/items/123?q=one\",\"errorCode\":1045}");
        second = error("{\"requestId\":\"other\",\"url\":\"/items/987?q=two\",\"errorCode\":1045}");
        assertThat(hash(first)).isEqualTo(hash(second));
        ((ObjectNode) second.get("exception")).put("message",
                second.at("/exception/message").stringValue().replace("1045", "1044"));
        assertThat(hash(first)).isNotEqualTo(hash(second));
    }

    @Test
    void prefersApplicationFramesAndUsesAtMostThree() {

        ObjectNode first = error("failure",
                "at org.springframework.web.DispatcherServlet.run(DispatcherServlet.java:10)",
                "at org.our.sadari.First.run(First.java:11)",
                "at org.our.sadari.Second.run(Second.java:12)",
                "at org.our.sadari.Third.run(Third.java:13)",
                "at org.our.sadari.Fourth.run(Fourth.java:14)");
        ObjectNode second = error("failure",
                "at java.base/java.lang.Thread.run(Thread.java:999)",
                "at org.our.sadari.First.run(First.java:100)",
                "at org.our.sadari.Second.run(Second.java:200)",
                "at org.our.sadari.Third.run(Third.java:300)",
                "at org.our.sadari.Other.run(Other.java:400)");
        assertThat(hash(first)).isEqualTo(hash(second));
        ((ObjectNode) second.get("exception")).set("stackTrace", mapper.valueToTree(List.of(
                "at org.our.sadari.First.run(First.java:1)",
                "at org.our.sadari.Different.run(Different.java:2)")));
        assertThat(hash(first)).isNotEqualTo(hash(second));
    }

    @Test
    void includesCauseClassesMessagesAndTheirFramesFromBothLocations() {

        String cause = "Caused by: java.sql.SQLException: connection refused id=123";
        ObjectNode first = error("wrapper", "at org.our.sadari.Controller.run(Controller.java:1)", cause,
                "at org.our.sadari.Database.connect(Database.java:2)");
        ObjectNode inMessage = error("wrapper\n" + cause
                + "\nat org.our.sadari.Database.connect(Database.java:999)",
                "at org.our.sadari.Controller.run(Controller.java:100)");
        assertThat(hash(first)).isEqualTo(hash(inMessage));
        ObjectNode other = error("wrapper", "at org.our.sadari.Controller.run(Controller.java:1)",
                cause.replace("SQLException", "SQLTimeoutException"),
                "at org.our.sadari.Database.connect(Database.java:2)");
        assertThat(hash(first)).isNotEqualTo(hash(other));
        other = error("wrapper", "at org.our.sadari.Controller.run(Controller.java:1)", cause,
                "at org.our.sadari.Database.query(Database.java:2)");
        assertThat(hash(first)).isNotEqualTo(hash(other));
    }

    @Test
    void usesDeepCauseFramesWithoutLettingAdditionalFramesChangeTheFingerprint() {

        String cause = "Caused by: java.sql.SQLException: dependency unavailable";
        ObjectNode first = error("wrapper", "at org.our.sadari.Controller.run(Controller.java:1)", cause,
                "at org.our.sadari.A.run(A.java:1)", "at org.our.sadari.B.run(B.java:2)",
                "at org.our.sadari.C.run(C.java:3)", "at org.our.sadari.D.run(D.java:4)");
        ObjectNode second = first.deepCopy();
        ((ObjectNode) second.get("exception")).set("stackTrace", mapper.valueToTree(List.of(cause,
                "at org.our.sadari.A.run(A.java:9)", "at org.our.sadari.B.run(B.java:8)",
                "at org.our.sadari.C.run(C.java:7)", "at org.our.sadari.Other.run(Other.java:6)")));
        assertThat(hash(first)).isEqualTo(hash(second));
    }

    @Test
    void hasDeterministicFallbacksWithoutFramesAndScopesSourcesAndEndpoints() {

        assertThat(hash(error("failure", "at invalid(Unknown Source)"))).isEqualTo(hash(error("failure")));
        ObjectNode first = error("user id=123 failed");
        first.set("requestContext", mapper.readTree("""
                {"method":"GET","route":"/api/items/{id}","requestId":"request-one"}
                """));
        ObjectNode second = error("user id=999 failed");
        second.set("requestContext", mapper.readTree("""
                {"method":"GET","route":"/api/items/{id}","requestId":"request-two"}
                """));
        assertThat(hash(first)).isEqualTo(hash(second));
        ((ObjectNode) second.get("requestContext")).put("route", "/api/orders/{id}");
        assertThat(hash(first)).isNotEqualTo(hash(second));
        second = first.deepCopy().put("source", "OTHER_SOURCE");
        assertThat(hash(first)).isNotEqualTo(hash(second));
        second = first.deepCopy().put("httpStatus", 503);
        assertThat(hash(first)).isNotEqualTo(hash(second));
        ((ObjectNode) first.get("exception")).put("type", "java.lang.IllegalArgumentException");
        assertThat(hash(first)).isNotEqualTo(hash(error("user id=123 failed")));
    }

    @Test
    void classifiesExceptionlessHttpFailuresUsingTheirRegisteredLocation() {

        ObjectNode first = error("unused");
        first.remove("exception");
        first.put("eventType", "HTTP_5XX").put("httpStatus", 500);
        first.set("requestContext", mapper.readTree("{\"method\":\"GET\",\"route\":\"/api/items/{id}\"}"));
        ObjectNode second = first.deepCopy();
        assertThat(hash(first)).isEqualTo(hash(second));
        second.put("httpStatus", 503);
        assertThat(hash(first)).isNotEqualTo(hash(second));
    }

    @Test
    void handlesLongMultilineInputsWithinABoundedTime() {

        ObjectNode input = error("short diagnostic\n".repeat(12000));
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThat(hash(input)).matches("[a-f0-9]{64}"));
    }

    @Test
    void rejectsMalformedNestedAndCrossLineFramesWhileKeepingModuleFrames() {

        assertThat(FingerprintV1.frameMethod("at org.our.sadari.Service.run(Service.java:1(nested))")).isNull();
        assertThat(FingerprintV1.frameMethod("at org.our.sadari.Service.run(Service.java:1\nnext)")).isNull();
        assertThat(FingerprintV1.frameMethod("at org.our.sadari.Service.run)Service.java:1)")).isNull();
        assertThat(FingerprintV1.frameMethod("at org.our.sadari.Service.run(Service.java:1")).isNull();
        assertThat(FingerprintV1.frameMethod("at module/org.our.sadari.Service.run(Service.java:1)"))
                .isEqualTo("org.our.sadari.Service.run");
    }

    @Test
    void boundsRepeatedUnclosedFrames() {

        for (int size : new int[] {30000, 90000, 240000}) {
            String malicious = "at p.C.m(".repeat(size / 9);
            assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> assertThat(FingerprintV1.frameMethod(malicious)).isNull());
        }
    }

    private String hash(ObjectNode input) {

        return normalizer.hash(input);
    }

    private ObjectNode error(String message, String... frames) {

        ObjectNode root = mapper.createObjectNode().put("source", "SADARI_TEST").put("service", "sadari-api")
                .put("environment", "prod").put("eventType", "UNHANDLED_EXCEPTION").put("httpStatus", 500);
        ObjectNode exception = mapper.createObjectNode().put("type", "java.lang.IllegalStateException")
                .put("message", message);
        exception.set("stackTrace", mapper.valueToTree(List.of(frames)));
        root.set("exception", exception);
        return root;
    }
}
