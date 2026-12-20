package com.team.assistant.workflow;

import com.team.assistant.Actor;
import com.team.assistant.domain.ApprovalStatus;
import com.team.assistant.domain.LeavePeriod;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import static com.team.assistant.domain.ApprovalStatus.*;
import static com.team.assistant.workflow.WorkflowStore.*;

record Approvals(WorkflowStore db) {
    private static final String SELECT = """
            SELECT id,approval_type,applicant,approver,start_at AS start_time,end_at AS end_time,days,
                   amount,reason,category,status,comment_text AS comment,version,created_at
            FROM approval""";

    Map<String, Object> query(Actor actor, Map<String, String> slots) {
        var query = db.new Query(SELECT, slots);
        query.filter("applicant=? OR approver=? OR reviewed_by=?", actor.id(), actor.id(), actor.id());
        if (slots.containsKey("status")) query.filter("status=?", slots.get("status"));
        if (slots.containsKey("approval_type")) query.filter("approval_type=?", slots.get("approval_type"));
        return Map.of("items", query.dates(slots, "created_at", "created_at").list("created_at DESC,id"));
    }

    private String route(String role, String applicant) {
        var ids = db.jdbc().queryForList("SELECT id FROM team_member WHERE role_code=? AND id<>? ORDER BY id",
                String.class, role, applicant);
        if (ids.size() != 1) throw invalid("未能确定唯一审批人，请检查审批配置。");
        return ids.getFirst();
    }

    private static String title(String type, String applicant, Fields fields) {
        if ("EXPENSE".equals(type)) {
            return "报销 · " + applicant + (fields.amount == null ? "" : " · " + fields.amount + " 元");
        }
        return "请假 · " + applicant + (fields.days == null ? "" : " · " + fields.days + " 天");
    }

    Map<String, Object> create(Actor actor, String intent, Map<String, String> slots) {
        requireMember(actor);
        boolean expense = intent.equals("APPROVAL_EXPENSE");
        String type = expense ? "EXPENSE" : "LEAVE";
        var fields = Fields.read(expense, slots, Map.of());
        boolean draft = "true".equals(slots.get("draft"));
        if (!draft) fields.requireComplete(expense);
        String id = newId("A");
        String approver = draft ? null : route("AM", actor.id());
        String title = title(type, actor.id(), fields);
        db.jdbc().update("""
                INSERT INTO approval(id,approval_type,applicant,start_at,end_at,days,amount,reason,category,status,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,'DRAFT',?)
                """, id, type, actor.id(), fields.start, fields.end, fields.days, fields.amount, fields.reason,
                fields.category, LocalDateTime.now(db.clock()).withNano(0));
        db.log().record(actor, "APPROVAL", id, "CREATE", null, "DRAFT", title, List.of(), null);
        if (!draft) {
            FLOW.require(DRAFT, SUBMITTED);
            db.jdbc().update("UPDATE approval SET status='SUBMITTED',approver=?,version=1 WHERE id=?", approver, id);
            db.log().record(actor, "APPROVAL", id, "SUBMIT", "DRAFT", "SUBMITTED", title, List.of(approver), null);
        }
        return db.one(SELECT + " WHERE id=?", id);
    }

    private Map<String, Object> lookup(Actor actor, String intent, Map<String, String> slots) {
        if (intent.equals("APPROVAL_ACT") && !slots.containsKey("id")) {
            String applicant = db.member(required(slots, "applicant"));
            permission(!actor.id().equals(applicant));
            return db.one(SELECT + """
                     WHERE applicant=? AND approval_type=? AND approver=? AND deleted=FALSE FOR UPDATE
                    """, applicant, required(slots, "approval_type"), actor.id());
        }
        return db.one(SELECT + " WHERE id=? AND deleted=FALSE FOR UPDATE", required(slots, "id"));
    }

    Map<String, Object> change(Actor actor, String intent, Map<String, String> slots) {
        var row = lookup(actor, intent, slots);
        String id = (String) row.get("id");
        String applicant = (String) row.get("applicant");
        String type = (String) row.get("approval_type");
        boolean expense = type.equals("EXPENSE");
        var before = ApprovalStatus.valueOf((String) row.get("status"));
        if (!intent.equals("APPROVAL_ACT")) {
            permission(actor.id().equals(applicant));
            if (before != DRAFT && before != REJECTED) throw invalid("只有草稿或被驳回的申请可以修改或删除。");
            checkVersion(row, slots);
            boolean deleted = intent.equals("APPROVAL_DELETE");
            var fields = Fields.read(expense, deleted ? Map.of() : slots, row);
            db.jdbc().update("""
                    UPDATE approval SET start_at=?,end_at=?,days=?,amount=?,reason=?,category=?,deleted=?,version=version+1
                    WHERE id=?
                    """, fields.start, fields.end, fields.days, fields.amount, fields.reason, fields.category, deleted, id);
            db.log().record(actor, "APPROVAL", id, deleted ? "DELETE" : "EDIT", before.name(),
                    deleted ? "DELETED" : before.name(), title(type, applicant, fields), List.of(), null);
            return deleted ? Map.of("id", id, "deleted", true) : db.one(SELECT + " WHERE id=?", id);
        }

        String action = required(slots, "action");
        var after = switch (action) {
            case "SUBMIT" -> SUBMITTED;
            case "REVIEW" -> IN_REVIEW;
            case "APPROVE" -> APPROVED;
            case "REJECT" -> REJECTED;
            default -> throw invalid("未知审批动作。");
        };
        String approver = (String) row.get("approver");
        if (before == APPROVED) throw invalid("已通过的申请不可回退。");
        before.checkActor(actor, applicant, approver, expense);
        checkVersion(row, slots);
        FLOW.require(before, after);
        var fields = Fields.read(expense, Map.of(), row);
        if (after == SUBMITTED) fields.requireComplete(expense);
        String comment = after == REJECTED ? text(required(slots, "comment"), 500) : text(slots.get("comment"), 500);
        String next = switch (after) {
            case SUBMITTED -> route("AM", applicant);
            case IN_REVIEW -> expense ? route("FIN", applicant) : approver;
            default -> null;
        };
        db.jdbc().update("""
                UPDATE approval SET status=?,approver=?,reviewed_by=?,comment_text=?,version=version+1 WHERE id=?
                """, after.name(), next, after == SUBMITTED ? null : actor.id(), comment, id);
        var receivers = next == null ? List.of(applicant) : actor.id().equals(next) ? List.<String>of() : List.of(next);
        db.log().record(actor, "APPROVAL", id, action, before.name(), after.name(),
                title(type, applicant, fields), receivers, null);
        return db.one(SELECT + " WHERE id=?", id);
    }

    private record Fields(LocalDateTime start, LocalDateTime end, BigDecimal days, BigDecimal amount,
                          String reason, String category) {
        static Fields read(boolean expense, Map<String, String> slots, Map<String, Object> old) {
            String reason = text(slots.getOrDefault("reason", (String) old.get("reason")), 500);
            String category = slots.getOrDefault(expense ? "expense_type" : "leave_type", (String) old.get("category"));
            if (expense) {
                if (category != null && !Set.of("交通", "餐饮", "办公用品", "差旅", "其他").contains(category)) {
                    throw invalid("无效的报销类别。");
                }
                BigDecimal amount = slots.containsKey("amount") ? positive(slots.get("amount")) : (BigDecimal) old.get("amount");
                return new Fields(null, null, null, amount, reason, category);
            }
            if (category != null && !Set.of("年假", "事假", "病假", "调休").contains(category)) {
                throw invalid("无效的请假类型。");
            }
            var start = slots.containsKey("start_time") ? time(slots.get("start_time")) : (LocalDateTime) old.get("start_time");
            var end = slots.containsKey("end_time") ? time(slots.get("end_time")) : (LocalDateTime) old.get("end_time");
            var days = slots.containsKey("days") ? positive(slots.get("days")) : (BigDecimal) old.get("days");
            if (days != null) LeavePeriod.checkDays(days);
            if (start != null && days != null && (slots.containsKey("start_time")
                    || slots.containsKey("days") || slots.containsKey("end_time"))) {
                var last = LeavePeriod.lastDay(start.toLocalDate(), days);
                if (slots.containsKey("end_time") && !end.toLocalDate().equals(last)) {
                    throw invalid("请假起止日期与工作日天数不一致。");
                }
                if (!slots.containsKey("end_time")) end = last.atTime(days.intValue() == 0 ? 13 : 18, 0);
            }
            if (start != null && end != null && !end.isAfter(start)) throw invalid("请假结束时间必须晚于开始时间。");
            return new Fields(start, end, days, null, reason, category);
        }

        private static BigDecimal positive(String raw) {
            if (!raw.matches("\\d{1,10}(?:\\.\\d{1,2})?") || new BigDecimal(raw).signum() <= 0) {
                throw invalid("请输入有效正数，最多两位小数。");
            }
            return new BigDecimal(raw);
        }

        void requireComplete(boolean expense) {
            if (expense && (amount == null || category == null)) throw invalid("请补充报销金额和类型。");
            if (!expense && (start == null || end == null || days == null || reason == null)) {
                throw invalid("请补充请假起止日期、天数和事由。");
            }
        }
    }
}
