package com.team.assistant.domain;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StateMachineTest {
    @Test void allTaskStatePairs() {
        checkMatrix(TaskStatus.values(), TaskStatus.FLOW, Set.of(
                "TODO-IN_PROGRESS", "TODO-CANCELLED", "IN_PROGRESS-DONE", "IN_PROGRESS-CANCELLED"));
    }

    @Test void allApprovalStatePairs() {
        checkMatrix(ApprovalStatus.values(), ApprovalStatus.FLOW, Set.of(
                "DRAFT-SUBMITTED", "SUBMITTED-IN_REVIEW", "IN_REVIEW-APPROVED",
                "IN_REVIEW-REJECTED", "REJECTED-SUBMITTED"));
    }

    private <S extends Enum<S>> void checkMatrix(S[] states, StateMachine<S> machine, Set<String> expected) {
        for (var from : states) {
            for (var to : states) {
                String pair = from + "-" + to;
                if (expected.contains(pair)) {
                    assertDoesNotThrow(() -> machine.require(from, to), pair);
                } else {
                    var e = assertThrows(BusinessException.class, () -> machine.require(from, to), pair);
                    assertEquals("INVALID_OPERATION", e.code());
                }
            }
        }
    }

    @Test void actorMustBeAuthorizedForBothDocumentAndStage() {
        var applicant = new Actor("1", "申请人", "RM");
        var pm = new Actor("2", "项目经理", "PM");
        var am = new Actor("3", "审批经理", "AM");
        var fin = new Actor("4", "财务", "FIN");
        for (var status : Set.of(ApprovalStatus.DRAFT, ApprovalStatus.REJECTED)) {
            status.checkActor(applicant, "1", null, false);
            denied(status, pm, "1", null, false);
            denied(status, am, "3", null, false);
        }
        ApprovalStatus.SUBMITTED.checkActor(am, "1", "3", true);
        ApprovalStatus.SUBMITTED.checkActor(pm, "1", "2", false);
        ApprovalStatus.IN_REVIEW.checkActor(am, "1", "3", false);
        ApprovalStatus.IN_REVIEW.checkActor(fin, "1", "4", true);
        denied(ApprovalStatus.SUBMITTED, pm, "1", "2", true);
        denied(ApprovalStatus.IN_REVIEW, am, "1", "3", true);
        denied(ApprovalStatus.IN_REVIEW, fin, "1", "4", false);
        denied(ApprovalStatus.IN_REVIEW, pm, "1", "3", false);
        denied(ApprovalStatus.IN_REVIEW, pm, "2", "2", false);
        denied(ApprovalStatus.APPROVED, am, "1", "3", false);
    }

    private void denied(ApprovalStatus state, Actor actor, String applicant, String approver, boolean expense) {
        var error = assertThrows(BusinessException.class,
                () -> state.checkActor(actor, applicant, approver, expense));
        assertEquals("PERMISSION_DENIED", error.code());
    }
}
