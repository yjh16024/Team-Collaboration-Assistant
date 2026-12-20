package com.team.assistant.workflow;

import com.team.assistant.Actor;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import static com.team.assistant.workflow.WorkflowStore.*;

record Events(WorkflowStore db) {
    private static final String SELECT = """
            SELECT id,title,start_at AS start_time,end_at AS end_time,creator,location,conflict_flag,version,created_at
            FROM calendar_event""";

    Map<String, Object> query(Actor actor, Map<String, String> slots) {
        var query = db.new Query(SELECT, slots);
        if (!actor.role().equals("PM")) {
            query.filter("id IN (SELECT event_id FROM event_participant WHERE member_id=?)", actor.id());
        }
        var items = query.dates(slots, "start_at", "end_at").list("start_at,id");
        items.forEach(item -> item.put("participants", participants((String) item.get("id"))));
        return Map.of("items", items);
    }

    private List<String> participants(String id) {
        return db.jdbc().queryForList("SELECT member_id FROM event_participant WHERE event_id=? ORDER BY member_id",
                String.class, id);
    }

    private List<String> resolve(Actor actor, String raw) {
        Set<String> members = new TreeSet<>();
        members.add(actor.id());
        if (raw != null) {
            for (var person : raw.split("[,，、]")) members.add(db.member(person.strip()));
        }
        permission(members.size() == 1 || actor.role().equals("PM"));
        return List.copyOf(members);
    }

    Map<String, Object> save(Actor actor, String intent, Map<String, String> slots) {
        requireMember(actor);
        boolean create = intent.equals("SCHEDULE_CREATE");
        String id = create ? newId("S") : required(slots, "id");
        Map<String, Object> old = create ? Map.of() : db.one(SELECT + " WHERE id=? AND deleted=FALSE FOR UPDATE", id);
        if (!create) {
            permission(actor.id().equals(old.get("creator")));
            checkVersion(old, slots);
        }
        if (intent.equals("SCHEDULE_DELETE")) {
            db.jdbc().update("UPDATE calendar_event SET deleted=TRUE,version=version+1 WHERE id=?", id);
            db.log().record(actor, "EVENT", id, "DELETE", "SCHEDULED", "DELETED",
                    (String) old.get("title"), participants(id), null);
            return Map.of("id", id, "deleted", true);
        }

        String title = create || slots.containsKey("title")
                ? text(required(slots, "title"), 200) : (String) old.get("title");
        String location = text(slots.getOrDefault("location", (String) old.get("location")), 200);
        var start = create || slots.containsKey("start_time")
                ? time(required(slots, "start_time")) : (LocalDateTime) old.get("start_time");
        var end = create || slots.containsKey("end_time")
                ? time(required(slots, "end_time")) : (LocalDateTime) old.get("end_time");
        if (!start.isBefore(end)) throw invalid("会议结束时间必须晚于开始时间。");
        var members = create || slots.containsKey("participants")
                ? resolve(actor, slots.get("participants")) : participants(id);

        // Lock participants in stable order. Never hold a transaction open while awaiting a human reply.
        for (var member : members) {
            db.jdbc().queryForObject("SELECT id FROM team_member WHERE id=? FOR UPDATE", String.class, member);
        }
        var conflicts = conflicts(id, members, start, end);
        if (!conflicts.isEmpty()) {
            String key = conflicts.stream().map(c -> c.get("id") + ":" + c.get("version"))
                    .collect(Collectors.joining(","));
            if (!"true".equals(slots.get("confirm")) || !key.equals(slots.get("confirm_conflicts"))) {
                return Map.of("conflicts", conflicts, "conflictKey", key);
            }
        }
        if (create) {
            db.jdbc().update("""
                    INSERT INTO calendar_event(id,title,start_at,end_at,creator,location,conflict_flag,created_at)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, id, title, start, end, actor.id(), location, !conflicts.isEmpty(), LocalDateTime.now(db.clock()));
        } else {
            db.jdbc().update("""
                    UPDATE calendar_event SET title=?,start_at=?,end_at=?,location=?,conflict_flag=?,version=version+1
                    WHERE id=?
                    """, title, start, end, location, !conflicts.isEmpty(), id);
            db.jdbc().update("DELETE FROM event_participant WHERE event_id=?", id);
        }
        for (var member : members) {
            db.jdbc().update("INSERT INTO event_participant(event_id,member_id) VALUES (?,?)", id, member);
        }
        db.log().record(actor, "EVENT", id, create ? "CREATE" : "EDIT", create ? null : "SCHEDULED",
                "SCHEDULED", title, members, start);
        var saved = db.one(SELECT + " WHERE id=?", id);
        saved.put("participants", members);
        return saved;
    }

    private List<Map<String, Object>> conflicts(String id, List<String> members, LocalDateTime start, LocalDateTime end) {
        String params = String.join(",", Collections.nCopies(members.size(), "?"));
        var args = new ArrayList<Object>(List.of(id, end, start));
        args.addAll(members);
        var hits = db.rows("""
                SELECT e.id,e.title,e.version,e.start_at,e.end_at
                FROM calendar_event e JOIN event_participant p ON p.event_id=e.id
                WHERE e.deleted=FALSE AND e.id<>? AND e.start_at<? AND e.end_at>?
                  AND p.member_id IN (%s) ORDER BY e.id FOR UPDATE
                """.formatted(params), args.toArray());
        Map<String, Map<String, Object>> unique = new LinkedHashMap<>();
        for (var row : hits) {
            var oldStart = (LocalDateTime) row.remove("start_at");
            var oldEnd = (LocalDateTime) row.remove("end_at");
            row.put("start_time", (oldStart.isAfter(start) ? oldStart : start).toString());
            row.put("end_time", (oldEnd.isBefore(end) ? oldEnd : end).toString());
            unique.put((String) row.get("id"), row);
        }
        return List.copyOf(unique.values());
    }
}
