package com.team.assistant.domain;

import java.util.Map;
import java.util.Set;

public enum TaskStatus {
    TODO, IN_PROGRESS, DONE, CANCELLED;

    public static final StateMachine<TaskStatus> FLOW = new StateMachine<>(Map.of(
            TODO, Set.of(IN_PROGRESS, CANCELLED),
            IN_PROGRESS, Set.of(DONE, CANCELLED)));
}
