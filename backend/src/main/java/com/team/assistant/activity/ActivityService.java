package com.team.assistant.activity;

import com.team.assistant.Actor;
import com.team.assistant.ChangeLog;
import com.team.assistant.SourceText;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class ActivityService implements ChangeLog {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ActivityService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void record(Actor actor, String kind, String id, String action, String before, String after,
                       String title, List<String> receivers, LocalDateTime when) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        String comment = SourceText.comment();
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                INSERT INTO audit_event(kind, object_id, actor_id, action_code, from_status, to_status,
                                        title, comment_text, source_text, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, kind);
            statement.setString(2, id);
            statement.setString(3, actor.id());
            statement.setString(4, action);
            statement.setString(5, before);
            statement.setString(6, after);
            statement.setString(7, title);
            statement.setString(8, comment);
            statement.setString(9, SourceText.current());
            statement.setObject(10, now);
            return statement;
        }, keys);
        long event = Objects.requireNonNull(keys.getKey()).longValue();
        String message = actor.name() + " · " + title + "（" + id + "）"
                + (before == null ? "" : " " + before + " →")
                + " " + (after == null ? action : after)
                + (when == null ? "" : " · " + when)
                + (comment == null || comment.isBlank() ? "" : " · " + comment);
        var recipients = new LinkedHashSet<>(receivers);
        for (String receiver : recipients) {
            jdbc.update("INSERT INTO notification(event_id, receiver, content) VALUES (?, ?, ?)",
                    event, receiver, message);
        }
        if (when == null || recipients.isEmpty() || "DELETE".equals(action)) return;

        // A later business change supersedes only future reminders. Do not modify delivered history.
        if ("TASK".equals(kind) && ("TODO".equals(after) || "IN_PROGRESS".equals(after))) {
            String assignee = recipients.getFirst();
            plan(event, kind, id, assignee, "due_soon", when.minusDays(1), title + " 将于一天后截止", now);
            plan(event, kind, id, assignee, "due", when, title + " 已到截止时间", now);
            plan(event, kind, id, assignee, "overdue", when.plusSeconds(1), title + " 已逾期", now);
        } else if ("EVENT".equals(kind) && !"DELETED".equals(after)) {
            for (String receiver : recipients) {
                plan(event, kind, id, receiver, "event_upcoming", when.minusMinutes(30), title + " 将于30分钟后开始", now);
                plan(event, kind, id, receiver, "event_start", when, title + " 已开始", now);
            }
        }
    }

    private void plan(long event, String kind, String id, String receiver, String type,
                      LocalDateTime trigger, String message, LocalDateTime now) {
        if (!trigger.isAfter(now)) return;
        jdbc.update("""
            INSERT INTO reminder(event_id, kind, object_id, receiver, reminder_type, trigger_at, content)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """, event, kind, id, receiver, type, trigger, message);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> query(Actor actor, String intent, Map<String, String> slots) {
        return Map.of("items", new ActivityQuery(jdbc, actor, slots).list(intent, LocalDateTime.now(clock)));
    }
}
