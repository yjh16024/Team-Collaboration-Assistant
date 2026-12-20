package com.team.assistant.interpretation;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import com.team.assistant.domain.LeavePeriod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Local extraction and the shared validation boundary for candidate model output. */
@Service
public class CommandParser {
    private static final Set<String> FILTERS = Set.of("id", "from", "to", "status");
    private static final Map<String, Set<String>> FIELDS = Map.ofEntries(
            Map.entry("TASK_CREATE", Set.of("title","assignee","end_time","priority")),
            Map.entry("TASK_UPDATE", Set.of("id","title","status")),
            Map.entry("TASK_QUERY", Set.of("id","from","to","status","assignee")),
            Map.entry("SCHEDULE_CREATE", Set.of("title","start_time","end_time","participants","location")),
            Map.entry("SCHEDULE_QUERY", FILTERS),
            Map.entry("APPROVAL_ACT", Set.of("id","applicant","approval_type","action","comment")),
            Map.entry("APPROVAL_LEAVE", Set.of("start_time","end_time","days","reason","leave_type")),
            Map.entry("APPROVAL_EXPENSE", Set.of("amount","expense_type","reason")),
            Map.entry("APPROVAL_QUERY", Set.of("id", "from", "to", "status", "approval_type")),
            Map.entry("REMINDER_QUERY", FILTERS), Map.entry("NOTIFICATION_QUERY", FILTERS),
            Map.entry("AUDIT_QUERY", FILTERS)
    );

    private final JdbcTemplate jdbc;
    private final ChineseTime time;

    public CommandParser(Clock clock, JdbcTemplate jdbc) {
        this.time = new ChineseTime(clock);
        this.jdbc = jdbc;
    }

    public Parsed parse(Actor actor, String text, String pendingIntent, Map<String,String> pendingSlots) {
        if (text == null || text.isBlank()) return clarify("UNKNOWN", Map.of(), "请告诉我需要办理的事项。");
        String command = text.strip().replaceAll("\\s+", "");
        String intent = LocalExtractor.identify(command);
        if ("UNKNOWN".equals(intent)) return clarify(intent, Map.of(), "你想办理哪项任务、日程或审批？请补充具体操作。");
        if ("TASK_CREATE".equals(pendingIntent) && command.matches("^(任务)?(内容|标题|名称).*")) intent = pendingIntent;
        boolean continuing = FIELDS.containsKey(Objects.toString(pendingIntent, ""))
                && (intent == null || intent.equals(pendingIntent));
        if (continuing) intent = pendingIntent;
        if (intent == null) throw unsupported();
        Map<String,String> slots = new HashMap<>();
        if (continuing && pendingSlots != null) slots.putAll(pendingSlots);
        LocalExtractor extractor = new LocalExtractor(time, members(), actor);
        extractor.extract(intent, command, slots, continuing);
        return validate(actor, intent, slots);
    }

    private List<String> members() {
        return jdbc.queryForList("select name from team_member order by id", String.class);
    }

    public Parsed validate(Actor actor, String intent, Map<String,String> slots) {
        if (intent == null || !FIELDS.containsKey(intent)) throw unsupported();
        Map<String,String> s = new HashMap<>();
        if (slots != null) slots.forEach((key,value) -> {
            if (key == null || !FIELDS.get(intent).contains(key)) throw invalid("存在不支持的参数，请重新描述操作。");
            if (value != null && !value.isBlank()) s.put(key, value.strip());
        });

        if (intent.endsWith("_QUERY")) {
            for (String field : List.of("from", "to")) {
                if (s.containsKey(field)) s.put(field, date(s.get(field)).toString());
            }
            if (s.containsKey("from") && s.containsKey("to") && s.get("from").compareTo(s.get("to")) > 0)
                throw invalid("查询结束日期不能早于开始日期。");
        } else if (!intent.equals("APPROVAL_ACT") && !actor.role().matches("PM|RM")) {
            throw denied("只有项目经理或普通成员能创建和处理个人业务。");
        }

        for (String key : List.of("assignee", "applicant", "participants")) {
            if (!s.containsKey(key)) continue;
            Set<String> ids = new LinkedHashSet<>();
            for (String name : s.get(key).split("[、,，和与]")) {
                String reference = name.matches("自己|我|本人") ? actor.id() : name.strip();
                List<String> found = jdbc.queryForList("select id from team_member where id=? or name=?",
                        String.class, reference, reference);
                if (found.size() != 1) {
                    s.remove(key);
                    return clarify(intent, s, "无法唯一确定「" + name + "」，请提供正确的成员姓名或工号。");
                }
                ids.add(found.getFirst());
            }
            if (ids.isEmpty() || (!key.equals("participants") && ids.size() > 1)) {
                s.remove(key);
                return clarify(intent, s, "请指定一位成员。");
            }
            s.put(key, String.join(",", ids));
        }
        if (s.containsKey("assignee") && !actor.id().equals(s.get("assignee")) && !"PM".equals(actor.role()))
            throw denied("你只能处理自己的任务，请联系项目经理分配或查看团队任务。");
        if (s.containsKey("participants") && !actor.id().equals(s.get("participants")) && !"PM".equals(actor.role()))
            throw denied("你只能创建自己的日程，团队会议请联系项目经理安排。");

        List<String> missing = new ArrayList<>();
        switch (intent) {
            case "TASK_CREATE" -> {
                require(s, "title", "任务标题", missing);
                require(s, "assignee", "负责人", missing);
                if (s.containsKey("end_time")) {
                    String due = s.get("end_time");
                    List<LocalTime> times = ChineseTime.times(due);
                    if (time.dates(due).isEmpty() || times.isEmpty() && due.matches(".*(上午|下午|晚上|中午).*")) {
                        missing.add("明确的截止日期和时刻");
                        s.remove("end_time");
                    } else {
                        s.put("end_time", date(due).atTime(times.isEmpty() ? LocalTime.of(23,59) : times.getFirst()).toString());
                    }
                }
            }
            case "TASK_UPDATE" -> {
                if (!s.containsKey("title")) require(s, "id", "任务编号", missing);
                require(s, "status", "目标状态", missing);
                if (s.containsKey("status") && !s.get("status").matches("IN_PROGRESS|DONE|CANCELLED"))
                    throw invalid("请指定开始、完成或取消任务。");
            }
            case "SCHEDULE_CREATE" -> {
                require(s, "title", "日程标题", missing);
                LocalDateTime start = scheduleTime(s, "start_time", null);
                LocalDateTime end = scheduleTime(s, "end_time", start == null ? null : start.toLocalDate());
                if (start == null) missing.add("开始日期和时刻");
                if (end == null) missing.add("结束时刻");
                if (start != null && end != null && !end.isAfter(start)) throw invalid("日程结束时间必须晚于开始时间。");
            }
            case "APPROVAL_ACT" -> {
                String action = s.getOrDefault("action", "");
                if (!action.matches("SUBMIT|REVIEW|APPROVE|REJECT")) throw invalid("请明确要提交、开始审批、通过还是驳回。");
                if (action.equals("SUBMIT") && !actor.role().matches("RM|PM"))
                    throw denied("只有申请人本人可以提交审批单。");
                if (!action.equals("SUBMIT") && (!actor.role().matches("AM|PM|FIN") || actor.id().equals(s.get("applicant"))))
                    throw denied("只有指定审批人可以操作，申请人不能自行审批。");
                if ("LEAVE".equals(s.get("approval_type")) && "FIN".equals(actor.role()))
                    throw denied("财务人员只能终审报销单。");
                if ("EXPENSE".equals(s.get("approval_type")) && action.matches("APPROVE|REJECT") && !"FIN".equals(actor.role()))
                    throw denied("报销终审仅限指定财务人员。");
                if (!s.containsKey("applicant") || !s.containsKey("approval_type")) require(s, "id", "审批单编号", missing);
                if ("REJECT".equals(action) && !s.containsKey("comment")) throw invalid("驳回审批单时必须说明理由。");
            }
            case "APPROVAL_LEAVE" -> {
                require(s, "start_time", "请假开始日期", missing);
                require(s, "reason", "请假事由", missing);
                leavePeriod(s, missing);
            }
            case "APPROVAL_EXPENSE" -> {
                require(s, "amount", "报销金额", missing);
                require(s, "expense_type", "报销类型", missing);
                if (s.containsKey("amount")) {
                    BigDecimal amount = positive(s.get("amount").replaceAll("[元块￥]", ""));
                    if (amount.scale() > 2 || amount.compareTo(new BigDecimal("9999999999.99")) > 0)
                        throw invalid("报销金额超出范围或小数超过两位。");
                    s.put("amount", amount.stripTrailingZeros().toPlainString());
                }
                if (!s.getOrDefault("expense_type", "其他").matches("交通|餐饮|办公用品|差旅|其他"))
                    throw invalid("报销类型请使用交通、餐饮、办公用品、差旅或其他。");
            }
        }
        if (!missing.isEmpty()) return clarify(intent, s, "请补充" + String.join("、", missing) + "。");
        return new Parsed(intent, s, null);
    }

    private LocalDateTime scheduleTime(Map<String,String> s, String field, LocalDate fallback) {
        if (!s.containsKey(field)) return null;
        String raw = s.get(field);
        LocalDate date = time.dates(raw).isEmpty() ? fallback : date(raw);
        List<LocalTime> clocks = ChineseTime.times(raw);
        if (date == null || clocks.isEmpty()) return null;
        LocalDateTime value = date.atTime(clocks.getFirst());
        s.put(field, value.toString());
        return value;
    }

    private void leavePeriod(Map<String,String> s, List<String> missing) {
        LocalDate start = s.containsKey("start_time") ? date(s.get("start_time")) : null;
        LocalDate end = s.containsKey("end_time") ? date(s.get("end_time")) : null;
        if (start != null) s.put("start_time", start.atTime(9,0).toString());
        if (!s.containsKey("days") && start != null && end != null) {
            if (end.isBefore(start) || end.isAfter(start.plusYears(2))) throw invalid("请核对请假起止日期。");
            s.put("days", Long.toString(start.datesUntil(end.plusDays(1)).filter(CommandParser::workday).count()));
        }
        if (!s.containsKey("days")) {
            missing.add("请假天数");
            return;
        }
        BigDecimal days = positive(s.get("days").replace("天","")).stripTrailingZeros();
        LeavePeriod.checkDays(days);
        s.put("days", days.toPlainString());
        if (start == null) return;
        LocalDate last = LeavePeriod.lastDay(start, days);
        if (end != null && !last.equals(end)) throw invalid("请假天数与起止日期不符，请核对工作日。");
        s.put("end_time", last.atTime(days.intValue() == 0 ? 13 : 18,0).toString());
    }

    private LocalDate date(String text) {
        List<LocalDate> dates = time.dates(text);
        if (dates.size() != 1) throw ChineseTime.invalid();
        return dates.getFirst();
    }

    private static BigDecimal positive(String raw) {
        if (!raw.matches("\\d{1,12}(?:\\.\\d{1,2})?")) throw invalid("请填写有效的正数。");
        BigDecimal value = new BigDecimal(raw);
        if (value.signum() <= 0) throw invalid("数值必须大于零。");
        return value;
    }

    private static boolean workday(LocalDate date) {
        return date.getDayOfWeek().getValue() <= 5;
    }

    private static void require(Map<String,String> s, String key, String label, List<String> missing) {
        if (!s.containsKey(key)) missing.add(label);
    }

    static BusinessException unsupported() {
        return new BusinessException("OUT_OF_SCOPE","目前仅支持任务、日程、审批以及相关记录查询，无法执行该请求。");
    }

    static BusinessException denied(String message) {
        return new BusinessException("PERMISSION_DENIED", message);
    }

    static BusinessException invalid(String message) {
        return new BusinessException("INVALID_OPERATION", message);
    }

    private static Parsed clarify(String intent, Map<String,String> slots, String question) {
        return new Parsed(intent, slots, question);
    }
}
