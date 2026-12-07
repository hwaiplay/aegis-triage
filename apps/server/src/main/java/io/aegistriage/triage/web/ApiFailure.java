package io.aegistriage.triage.web;

final class ApiFailure extends RuntimeException {

    enum Reason {
        UNAUTHORIZED(401, "TRIAGE_UNAUTHORIZED", "Authentication failed."),
        FORBIDDEN(403, "TRIAGE_FORBIDDEN", "Decision permission is required for this source."),
        STATE_CONFLICT(409, "TRIAGE_STATE_CONFLICT", "Refresh the current event and decision before retrying."),
        INVALID(400, "TRIAGE_INVALID_INPUT", "Invalid event or query."),
        OUT_OF_SCOPE(400, "TRIAGE_EVENT_OUT_OF_SCOPE", "Event is outside the collection scope."),
        NOT_FOUND(404, "TRIAGE_EVENT_NOT_FOUND", "Event not found."),
        CONFLICT(409, "TRIAGE_EVENT_CONFLICT", "Event identifier was reused with a different payload."),
        TOO_LARGE(413, "TRIAGE_PAYLOAD_TOO_LARGE", "Payload exceeds the byte limit."),
        METHOD(405, "TRIAGE_METHOD_NOT_ALLOWED", "HTTP method is not supported."),
        MEDIA(415, "TRIAGE_UNSUPPORTED_MEDIA", "Only uncompressed UTF-8 application/json is supported."),
        UNAVAILABLE(503, "TRIAGE_STORAGE_UNAVAILABLE", "Receipt or lookup is temporarily unavailable."),
        INTERNAL(500, "TRIAGE_INTERNAL_ERROR", "Request could not be processed.");

        final int status;
        final String code;
        final String detail;

        Reason(int status, String code, String detail) {

            this.status = status;
            this.code = code;
            this.detail = detail;
        }
    }

    final Reason reason;

    ApiFailure(Reason reason) {

        super(reason.code);
        this.reason = reason;
    }

    static void require(boolean condition) {

        if (!condition) {
            throw new ApiFailure(Reason.INVALID);
        }
    }
}
