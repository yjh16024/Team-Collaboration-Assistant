package com.team.assistant.activity;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import com.team.assistant.SourceText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ActivityServiceTest {
    private final SingleConnectionDataSource db = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;DATABASE_TO_LOWER=TRUE", "sa", "", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final Actor zhang = new Actor("U001", "张三", "RM");
    private final Actor li = new Actor("U002", "李四", "RM");
    private final Actor manager = new Actor("U003", "王五", "PM");
    private final Actor finance = new Actor("U005", "钱七", "FIN");

    @BeforeEach
    void migrate() {
        var scripts = new ResourceDatabasePopulator();
        scripts.setSqlScriptEncoding("UTF-8");
        for (String script : List.of("V1__team.sql", "V2__workflow.sql", "V3__activity.sql")) {
            scripts.addScript(new ClassPathResource("db/migration/" + script));
        }
        scripts.execute(db);
    }

    @AfterEach
    void close() {
        db.destroy();
    }

    private ActivityService at(String dateTime) {
        var time = LocalDateTime.parse(dateTime).atZone(ZoneId.of("Asia/Shanghai"));
        return new ActivityService(jdbc, Clock.fixed(time.toInstant(), time.getZone()));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(ActivityService service, Actor actor, String query,
                                             Map<String, String> slots) {
        return (List<Map<String, Object>>) service.query(actor, query, slots).get("items");
    }

    private List<Object> reminders(String now, Actor user, String id) {
        return items(at(now), user, "REMINDER_QUERY", Map.of("id", id))
                .stream().map(item -> item.get("type")).toList();
    }

    @Test
    void scheduledRemindersAreReadOnlyAndScopedToTheRecipient() {
        assertThat(reminders("2026-12-16T09:29", zhang, "S001")).isEmpty();
        assertThat(reminders("2026-12-16T09:30", zhang, "S001")).containsExactly("event_upcoming");
        assertThat(reminders("2026-12-16T10:00", manager, "S001")).containsExactly("event_start", "event_upcoming");
        assertThat(reminders("2026-12-16T10:00", li, "S001")).isEmpty();
        assertThat(reminders("2026-12-18T23:59", zhang, "T001")).containsExactly("due", "due_soon");
        assertThat(reminders("2026-12-18T23:59:01", zhang, "T001")).containsExactly("overdue", "due", "due_soon");
        assertThat(reminders("2026-12-18T23:59:01", zhang, "T003")).isEmpty();
    }

    @Test
    void transitionsPreserveTriggeredHistoryOnlyAndNotifyEachPartyOnce() {
        var receivers = List.of(zhang.id(), manager.id(), zhang.id());
        var deadline = LocalDateTime.parse("2026-12-24T12:00");
        at("2026-12-20T10:00").record(manager, "TASK", "T099", "CREATE", null, "TODO", "开发", receivers, deadline);
        at("2026-12-21T10:00").record(zhang, "TASK", "T099", "START", "TODO", "IN_PROGRESS", "开发", receivers, deadline);
        var completed = at("2026-12-23T12:10");
        completed.record(zhang, "TASK", "T099", "FINISH", "IN_PROGRESS", "DONE", "开发", receivers, deadline);
        assertThat(reminders("2026-12-25T10:00", zhang, "T099")).containsExactly("due_soon");
        assertThat(reminders("2026-12-25T10:00", manager, "T099")).isEmpty();
        var audit = items(completed, manager, "AUDIT_QUERY", Map.of("id", "T099", "kind", "TASK"));
        assertThat(audit).extracting(e -> e.get("toStatus")).containsExactly("TODO", "IN_PROGRESS", "DONE");
        for (Actor party : List.of(zhang, manager)) {
            var notices = items(completed, party, "NOTIFICATION_QUERY", Map.of());
            assertThat(notices).extracting(e -> e.get("eventId"))
                    .containsExactlyElementsOf(audit.reversed().stream().map(a -> a.get("id")).toList());
        }
        assertThat(items(completed, li, "AUDIT_QUERY", Map.of())).isEmpty();
        assertThat(items(completed, li, "NOTIFICATION_QUERY", Map.of("receiver", zhang.id()))).isEmpty();
    }

    @Test
    void movingThenDeletingAnEventDoesNotEraseAlreadyTriggeredReminders() {
        var receivers = List.of(zhang.id(), li.id());
        var time = LocalDateTime.parse("2026-12-23T10:00");
        var created = at("2026-12-20T10:00");
        created.record(manager, "EVENT", "S009", "CREATE", null, "ACTIVE", "例会", receivers, time);
        created.record(manager, "EVENT", "S009", "EDIT", "ACTIVE", "ACTIVE", "例会", receivers, time.plusDays(1));
        assertThat(reminders("2026-12-23T10:00", zhang, "S009")).isEmpty();
        at("2026-12-24T09:45").record(manager, "EVENT", "S009", "DELETE", "ACTIVE", "DELETED", "例会", receivers, time);
        for (Actor attendee : List.of(zhang, li)) {
            assertThat(reminders("2026-12-24T10:00", attendee, "S009")).containsExactly("event_upcoming");
        }
    }

    @Test
    void approvalOpinionAndSourceAreTraceableWithRoleAndDateFilters() {
        var reviewer = new Actor("U004", "赵六", "AM");
        var service = at("2026-12-16T23:59:59");
        new SourceText("驳回 A001，缺少说明", "缺少说明").run(() -> {
            service.record(reviewer, "APPROVAL", "A001", "REJECT", "IN_REVIEW", "REJECTED", "请假", List.of(zhang.id()), null);
            return null;
        });
        service.record(reviewer, "APPROVAL", "A002", "ACCEPT", "SUBMITTED", "IN_REVIEW", "报销", List.of(finance.id()), null);
        var audit = items(service, zhang, "AUDIT_QUERY", Map.of("actor", reviewer.id(), "from", "2026-12-16", "to", "2026-12-16"));
        assertThat(audit).singleElement().satisfies(entry -> assertThat(entry)
                .containsEntry("objectId", "A001").containsEntry("comment", "缺少说明")
                .containsEntry("sourceText", "驳回 A001，缺少说明"));
        var notices = items(service, zhang, "NOTIFICATION_QUERY", Map.of("eventId", audit.getFirst().get("id").toString()));
        assertThat(notices.getFirst().get("content").toString()).contains("缺少说明");
        assertThat(items(service, finance, "AUDIT_QUERY", Map.of())).singleElement()
                .satisfies(entry -> assertThat(entry).containsEntry("objectId", "A002").containsEntry("comment", null));
        assertThat(items(service, manager, "AUDIT_QUERY", Map.of("from", "2026-12-17"))).isEmpty();
        assertThatThrownBy(() -> service.query(zhang, "AUDIT_QUERY", Map.of("to", "bad")))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void businessRollbackDoesNotLeaveOrphanEventsOrNotifications() {
        var service = at("2026-12-16T12:00");
        new TransactionTemplate(new DataSourceTransactionManager(db)).executeWithoutResult(tx -> {
            service.record(manager, "TASK", "T777", "CREATE", null, "TODO", "测试", List.of(zhang.id()),
                    LocalDateTime.parse("2026-12-19T12:00"));
            tx.setRollbackOnly();
        });
        assertThat(items(service, manager, "AUDIT_QUERY", Map.of())).isEmpty();
        assertThat(items(service, zhang, "NOTIFICATION_QUERY", Map.of())).isEmpty();
        assertThat(reminders("2026-12-20T12:00", zhang, "T777")).isEmpty();
    }
}
