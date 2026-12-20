package com.team.assistant.workflow;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import com.team.assistant.ChangeLog;
import java.time.Clock;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One transaction per operation, including the change log and notification writes. */
@Service
public class Workflows {
    private final Tasks tasks;
    private final Events events;
    private final Approvals approvals;

    public Workflows(JdbcTemplate jdbc, ChangeLog log, Clock clock) {
        var store = new WorkflowStore(jdbc, log, clock);
        tasks = new Tasks(store);
        events = new Events(store);
        approvals = new Approvals(store);
    }

    @Transactional
    public Map<String, Object> execute(Actor actor, String intent, Map<String, String> slots) {
        return switch (intent) {
            case "TASK_QUERY" -> tasks.query(actor, slots);
            case "TASK_CREATE" -> tasks.create(actor, slots);
            case "TASK_UPDATE", "TASK_EDIT", "TASK_DELETE" -> tasks.change(actor, intent, slots);
            case "SCHEDULE_QUERY" -> events.query(actor, slots);
            case "SCHEDULE_CREATE", "SCHEDULE_EDIT", "SCHEDULE_DELETE" -> events.save(actor, intent, slots);
            case "APPROVAL_QUERY" -> approvals.query(actor, slots);
            case "APPROVAL_LEAVE", "APPROVAL_EXPENSE" -> approvals.create(actor, intent, slots);
            case "APPROVAL_ACT", "APPROVAL_EDIT", "APPROVAL_DELETE" -> approvals.change(actor, intent, slots);
            default -> throw new BusinessException("OUT_OF_SCOPE", "不支持该操作。");
        };
    }
}
