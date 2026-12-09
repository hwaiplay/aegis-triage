package io.aegistriage.triage;

import org.springframework.jdbc.core.JdbcTemplate;

/** 테스트 소유 출처에 연결된 Task 3c FK만 역순으로 정리. 전역 기간 예산은 보존. */
public final class AnalysisFixtureCleanup {

    private AnalysisFixtureCleanup() {
    }

    public static void forSource(JdbcTemplate jdbc, long sourceId) {

        // 합성 출처의 가드만 제거하는 테스트 관리자 정리. 운영 정리기는 가드를 보존
        jdbc.update("DELETE FROM TB_TRIAGE_REPLAY_GUARD WHERE TRIAGE_SOURCE_SN=?", sourceId);

        jdbc.update("""
                UPDATE TB_TRIAGE_EXECUTION_GATE gate JOIN CT_TRIAGE_ACTION_EXECUTION execution
                ON execution.TRIAGE_ACTION_EXECUTION_SN=gate.ACTIVE_EXECUTION_SN
                JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN=execution.TRIAGE_EVENT_SN
                SET gate.ACTIVE_EXECUTION_SN=NULL, gate.LEASE_UNTIL_DT=NULL
                WHERE event.TRIAGE_SOURCE_SN=?
                """, sourceId);
        jdbc.update("""
                DELETE execution FROM CT_TRIAGE_ACTION_EXECUTION execution JOIN CT_TRIAGE_EVENT event
                ON event.TRIAGE_EVENT_SN=execution.TRIAGE_EVENT_SN WHERE event.TRIAGE_SOURCE_SN=?
                """, sourceId);
        jdbc.update("""
                DELETE history FROM TH_TRIAGE_EVENT_STATE history JOIN CT_TRIAGE_EVENT event
                ON event.TRIAGE_EVENT_SN=history.TRIAGE_EVENT_SN
                WHERE event.TRIAGE_SOURCE_SN=? AND history.TRIAGE_ACTION_DECISION_SN IS NOT NULL
                """, sourceId);
        jdbc.update("""
                DELETE decision FROM TH_TRIAGE_ACTION_DECISION decision JOIN CT_TRIAGE_EVENT event
                ON event.TRIAGE_EVENT_SN=decision.TRIAGE_EVENT_SN WHERE event.TRIAGE_SOURCE_SN=?
                """, sourceId);
        jdbc.update("""
                UPDATE TB_TRIAGE_AI_BUDGET budget
                JOIN CT_TRIAGE_ANALYSIS_JOB job ON job.TRIAGE_ANALYSIS_JOB_SN = budget.TRIAGE_ANALYSIS_JOB_SN
                JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = job.TRIAGE_EVENT_SN
                SET budget.TRIAGE_ANALYSIS_JOB_SN = NULL, budget.ACTIVE_EXECUTION_ID = NULL,
                    budget.CLAIM_EXPIRES_DT = NULL
                WHERE event.TRIAGE_SOURCE_SN = ? AND budget.PERIOD_CD = 'GLOBAL'
                """, sourceId);
        jdbc.update("""
                UPDATE TB_TRIAGE_NOTIFICATION_GATE gate
                JOIN CT_TRIAGE_NOTIFICATION notification ON notification.TRIAGE_NOTIFICATION_SN=gate.TRIAGE_NOTIFICATION_SN
                JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN=notification.TRIAGE_EVENT_SN
                SET gate.TRIAGE_NOTIFICATION_SN=NULL, gate.EXECUTION_ID=NULL, gate.CLAIM_EXPIRES_DT=NULL
                WHERE event.TRIAGE_SOURCE_SN=?
                """, sourceId);
        for (String table : new String[] {"CT_TRIAGE_NOTIFICATION", "CT_TRIAGE_ACTION", "CT_TRIAGE_ANALYSIS",
                "CT_TRIAGE_ANALYSIS_ATTEMPT", "CT_TRIAGE_ANALYSIS_JOB"}) {
            String relation = table.equals("CT_TRIAGE_ANALYSIS_ATTEMPT")
                    ? "JOIN CT_TRIAGE_ANALYSIS_JOB job ON job.TRIAGE_ANALYSIS_JOB_SN = owned.TRIAGE_ANALYSIS_JOB_SN "
                            + "JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = job.TRIAGE_EVENT_SN "
                    : "JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = owned.TRIAGE_EVENT_SN ";
            jdbc.update("DELETE owned FROM " + table + " owned " + relation
                    + "WHERE event.TRIAGE_SOURCE_SN = ?", sourceId);
        }
    }
}
