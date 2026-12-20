package com.team.assistant.activity;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Per-request query. No identifiers or SQL fragments are taken from user input. */
final class ActivityQuery {
    private final NamedParameterJdbcTemplate jdbc;
    private final Actor actor;
    private final Map<String, String> slots;
    private final Map<String, Object> params = new HashMap<>();

    ActivityQuery(JdbcTemplate jdbc, Actor actor, Map<String, String> slots) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.actor = actor;
        this.slots = slots;
        params.put("me", actor.id());
    }

    List<Map<String, Object>> list(String intent, LocalDateTime now) {
        params.put("now", now);
        return switch (intent) {
            case "AUDIT_QUERY" -> jdbc.queryForList("""
                    SELECT a.id AS "id", a.kind AS "kind", a.object_id AS "objectId",
                           a.action_code AS "action", a.actor_id AS "actor", a.title AS "title",
                           a.from_status AS "fromStatus", a.to_status AS "toStatus",
                           a.occurred_at AS "at", a.comment_text AS "comment", a.source_text AS "sourceText"
                    FROM audit_event a WHERE
                    """ + visibility() + filters("a", "a.occurred_at") + " ORDER BY a.id", params);
            case "NOTIFICATION_QUERY" -> jdbc.queryForList("""
                    SELECT n.id AS "id", n.event_id AS "eventId", n.receiver AS "receiver",
                           n.content AS "content", n.is_read AS "isRead", a.kind AS "kind",
                           a.object_id AS "objectId", a.action_code AS "action", a.actor_id AS "actor",
                           a.title AS "title", a.from_status AS "fromStatus", a.to_status AS "toStatus",
                           a.occurred_at AS "at"
                    FROM notification n JOIN audit_event a ON a.id = n.event_id WHERE n.receiver = :me
                    """ + filters("a", "a.occurred_at") + " ORDER BY n.id DESC", params);
            case "REMINDER_QUERY" -> jdbc.queryForList("""
                    SELECT r.id AS "id", r.kind AS "kind", r.object_id AS "objectId",
                           r.receiver AS "receiver", r.reminder_type AS "type", r.trigger_at AS "at",
                           r.content AS "content", r.is_read AS "isRead"
                    FROM reminder r WHERE r.receiver = :me AND r.trigger_at <= :now
                      AND NOT EXISTS (
                          SELECT 1 FROM audit_event change_log
                          WHERE change_log.kind = r.kind AND change_log.object_id = r.object_id
                            AND change_log.id > COALESCE(r.event_id, 0)
                            AND change_log.occurred_at < r.trigger_at
                      )
                    """ + filters("r", "r.trigger_at") + " ORDER BY r.trigger_at DESC, r.id DESC", params);
            default -> throw new BusinessException("OUT_OF_SCOPE", "暂不支持该查询。");
        };
    }

    private String visibility() {
        if ("PM".equals(actor.role())) return "1 = 1";
        if ("FIN".equals(actor.role())) {
            return """
                    (a.kind = 'APPROVAL' AND EXISTS (
                        SELECT 1 FROM approval p WHERE p.id = a.object_id AND p.approval_type = 'EXPENSE'
                    ))
                    """;
        }
        return """
                (a.actor_id = :me
                 OR EXISTS (SELECT 1 FROM notification n WHERE n.event_id = a.id AND n.receiver = :me)
                 OR (a.kind = 'APPROVAL' AND EXISTS (
                       SELECT 1 FROM approval p WHERE p.id = a.object_id
                         AND (p.applicant = :me OR p.approver = :me)
                 )))
                """;
    }

    private String filters(String table, String time) {
        var sql = new StringBuilder();
        equal(sql, table + ".object_id", "id");
        equal(sql, table + ".kind", "kind");
        if ("a".equals(table)) {
            equal(sql, "a.actor_id", "actor");
            equal(sql, "a.id", "eventId");
        }
        try {
            if (slots.containsKey("from")) {
                sql.append(" AND ").append(time).append(" >= :startAt");
                params.put("startAt", date(slots.get("from"), false));
            }
            if (slots.containsKey("to")) {
                sql.append(" AND ").append(time).append(" < :endAt");
                params.put("endAt", date(slots.get("to"), true));
            }
        } catch (DateTimeException ex) {
            throw new BusinessException("INVALID_OPERATION", "日期格式无效，请使用 2026-12-18 这样的日期。");
        }
        return sql.toString();
    }

    private static LocalDateTime date(String value, boolean upper) {
        if (value.contains("T")) return LocalDateTime.parse(value);
        return LocalDate.parse(value).plusDays(upper ? 1 : 0).atStartOfDay();
    }

    private void equal(StringBuilder sql, String column, String key) {
        if (slots.containsKey(key)) {
            sql.append(" AND ").append(column).append(" = :").append(key);
            params.put(key, slots.get(key));
        }
    }
}
