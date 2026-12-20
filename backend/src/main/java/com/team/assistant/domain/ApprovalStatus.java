package com.team.assistant.domain;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import java.util.Map;
import java.util.Set;

public enum ApprovalStatus {
    DRAFT, SUBMITTED, IN_REVIEW, APPROVED, REJECTED;

    public static final StateMachine<ApprovalStatus> FLOW = new StateMachine<>(Map.of(
            DRAFT, Set.of(SUBMITTED),
            SUBMITTED, Set.of(IN_REVIEW),
            IN_REVIEW, Set.of(APPROVED, REJECTED),
            REJECTED, Set.of(SUBMITTED)));

    public void checkActor(Actor actor, String applicant, String approver, boolean expense) {
        boolean owner = actor.id().equals(applicant);
        boolean allowed = switch (this) {
            case DRAFT, REJECTED -> owner && Set.of("PM", "RM").contains(actor.role());
            case SUBMITTED, IN_REVIEW -> !owner && actor.id().equals(approver)
                    && (expense ? actor.role().equals(this == SUBMITTED ? "AM" : "FIN")
                                : Set.of("PM", "AM").contains(actor.role()));
            case APPROVED -> false;
        };
        if (!allowed) {
            throw new BusinessException("PERMISSION_DENIED", "仅申请人可提交，仅指定且具备相应权限的审批人可审批，不能自批。");
        }
    }
}
