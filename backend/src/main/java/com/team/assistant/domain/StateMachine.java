package com.team.assistant.domain;

import com.team.assistant.BusinessException;
import java.util.Map;
import java.util.Set;

/** Shared finite-state validator. A missing row represents a terminal state. */
public final class StateMachine<S extends Enum<S>> {
    private final Map<S, Set<S>> transitions;

    StateMachine(Map<S, Set<S>> transitions) {
        this.transitions = transitions;
    }

    public void require(S from, S to) {
        var allowed = transitions.getOrDefault(from, Set.of());
        if (!allowed.contains(to)) {
            throw new BusinessException("INVALID_OPERATION", "不允许从 " + from + " 变为 " + to
                    + (allowed.isEmpty() ? "，已经是最终状态。" : "，允许的下一状态为 " + allowed));
        }
    }
}
