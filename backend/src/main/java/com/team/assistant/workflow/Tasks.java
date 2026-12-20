package com.team.assistant.workflow;

import com.team.assistant.Actor;
import com.team.assistant.domain.TaskStatus;
import java.time.LocalDateTime;
import java.util.*;
import static com.team.assistant.workflow.WorkflowStore.*;

record Tasks(WorkflowStore db) {
    private static final String SELECT = """
            SELECT id,title,assignee,creator,due_at AS end_time,priority,status,version,created_at,updated_at
            FROM task""";

    Map<String, Object> query(Actor actor, Map<String, String> slots) {
        requireMember(actor);
        var query = db.new Query(SELECT, slots);
        if (!actor.role().equals("PM")) query.filter("assignee=? OR creator=?", actor.id(), actor.id());
        if (slots.containsKey("status")) query.filter("status=?", slots.get("status"));
        if (slots.containsKey("assignee")) query.filter("assignee=?", db.member(slots.get("assignee")));
        if (slots.containsKey("title")) query.filter("title=?", slots.get("title"));
        return Map.of("items", query.dates(slots, "due_at", "due_at").list("due_at,id"));
    }

    private String assignee(Actor actor, String raw) {
        String id = db.member(raw);
        permission(actor.id().equals(id) || actor.role().equals("PM"));
        String role = db.jdbc().queryForObject("SELECT role_code FROM team_member WHERE id=?", String.class, id);
        permission(Set.of("RM", "PM").contains(role));
        return id;
    }

    private String priority(String value) {
        if (!Set.of("高", "中", "低").contains(value)) throw invalid("任务优先级应为高、中或低。");
        return value;
    }

    Map<String, Object> create(Actor actor, Map<String, String> slots) {
        requireMember(actor);
        String id = newId("T");
        String title = text(required(slots, "title"), 200);
        String assignee = assignee(actor, required(slots, "assignee"));
        LocalDateTime due = time(slots.get("end_time"));
        var now = LocalDateTime.now(db.clock()).withNano(0);
        db.jdbc().update("""
                INSERT INTO task (id,title,assignee,creator,due_at,priority,status,created_at,updated_at)
                VALUES (?,?,?,?,?,?,'TODO',?,?)
                """, id, title, assignee, actor.id(), due, priority(slots.getOrDefault("priority", "中")), now, now);
        db.log().record(actor, "TASK", id, "CREATE", null, "TODO", title, List.of(assignee), due);
        return db.one(SELECT + " WHERE id=?", id);
    }

    Map<String, Object> change(Actor actor, String intent, Map<String, String> slots) {
        requireMember(actor);
        Map<String, Object> row;
        if (slots.containsKey("id") || !intent.equals("TASK_UPDATE")) {
            row = db.one(SELECT + " WHERE deleted=FALSE AND id=? FOR UPDATE", required(slots, "id"));
        } else {
            row = db.one(SELECT + " WHERE deleted=FALSE AND title=? AND assignee=? FOR UPDATE",
                    required(slots, "title"), actor.id());
        }
        String id = (String) row.get("id");
        String owner = (String) row.get("assignee");
        String creator = (String) row.get("creator");
        boolean transition = intent.equals("TASK_UPDATE");
        permission(actor.id().equals(owner) || (!transition && actor.id().equals(creator)));
        checkVersion(row, slots);
        String title = (String) row.get("title");
        String assigned = owner;
        String priority = (String) row.get("priority");
        LocalDateTime due = (LocalDateTime) row.get("end_time");
        var before = TaskStatus.valueOf((String) row.get("status"));
        var after = before;
        boolean deleted = intent.equals("TASK_DELETE");
        if (transition) {
            try {
                after = TaskStatus.valueOf(required(slots, "status"));
            } catch (IllegalArgumentException e) {
                throw invalid("未知任务状态。");
            }
            TaskStatus.FLOW.require(before, after);
        } else {
            permission(actor.id().equals(creator));
            if (before == TaskStatus.DONE || before == TaskStatus.CANCELLED) throw invalid("任务已结束，无法修改或删除。");
            if (!deleted) {
                title = text(slots.getOrDefault("title", title), 200);
                if (slots.containsKey("assignee")) assigned = assignee(actor, slots.get("assignee"));
                if (slots.containsKey("end_time")) due = time(slots.get("end_time"));
                priority = priority(slots.getOrDefault("priority", priority));
            }
        }
        db.jdbc().update("""
                UPDATE task SET title=?,assignee=?,due_at=?,priority=?,status=?,deleted=?,version=version+1,updated_at=?
                WHERE id=?
                """, title, assigned, due, priority, after.name(), deleted,
                LocalDateTime.now(db.clock()).withNano(0), id);
        var receivers = new LinkedHashSet<>(List.of(assigned, creator, owner));
        db.log().record(actor, "TASK", id, intent.substring(5), before.name(),
                deleted ? "DELETED" : after.name(), title, List.copyOf(receivers), due);
        return deleted ? Map.of("id", id, "deleted", true) : db.one(SELECT + " WHERE id=?", id);
    }
}
