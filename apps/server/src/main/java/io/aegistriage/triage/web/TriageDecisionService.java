package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageDecisionPersistence;
import io.aegistriage.triage.TriageDecisionPersistence.Command;
import io.aegistriage.triage.TriageDecisionPersistence.Receipt;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("db")
final class TriageDecisionService {

    private final TriageDecisionPersistence persistence;
    private final TriageDecisionSettings settings;
    private final TriageApprovalSnapshot snapshots;
    private final TriageAiSettings ai;

    TriageDecisionService(TriageDecisionPersistence persistence, TriageDecisionSettings settings,
            TriageApprovalSnapshot snapshots, TriageAiSettings ai) {

        this.persistence = persistence;
        this.settings = settings;
        this.snapshots = snapshots;
        this.ai = ai;
    }

    void authorize(long eventId) {

        try {
            persistence.authorize(eventId, settings.authority());
        } catch (TriageDecisionPersistence.Failure failure) {
            throw mapped(failure);
        }
    }

    Receipt decide(Command command) {

        try {
            return persistence.decide(command, settings.authority(), review -> {
                try {
                    var action = snapshots.safeView(review.actionJson(), review.actionHash(), ai.apiKey());
                    boolean bound = action != null && action.has("snapshotVersion");
                    return action != null && snapshots.matches(new Candidate(review.eventId(), review.analysisId(),
                            review.analysisVersion(), review.resultJson(), review.contextJson(), review.configJson()),
                            review.actionJson(), review.actionHash(), ai.apiKey())
                            && (!review.approved() || !snapshots.reviewOnly(action) && ai.snapshot().targets().contains(
                                action.path("targetRef").stringValue()) && (!bound || snapshots.executable(action)));
                } catch (TriageApprovalSnapshot.InvalidSnapshot exception) {
                    return false;
                }
            });
        } catch (TriageDecisionPersistence.Failure failure) {
            throw mapped(failure);
        }
    }

    private ApiFailure mapped(TriageDecisionPersistence.Failure failure) {

        return new ApiFailure(switch (failure.kind()) {
            case FORBIDDEN -> ApiFailure.Reason.FORBIDDEN;
            case NOT_FOUND -> ApiFailure.Reason.NOT_FOUND;
            case CONFLICT -> ApiFailure.Reason.STATE_CONFLICT;
            case UNAVAILABLE -> ApiFailure.Reason.UNAVAILABLE;
        });
    }
}
