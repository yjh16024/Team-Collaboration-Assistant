package com.team.assistant.interpretation;

import com.team.assistant.Actor;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.team.assistant.interpretation.CommandParser.*;

/** A finite set of supported Chinese expressions for offline demos and read-only queries. */
final class LocalExtractor {
    private static final String QUERY = "查询|查一下|查看|看看|查查|哪些|有什么|有啥|有无|有没有|多少|列表|进度|结果|了吗|怎么样|在哪|待我审批|待审批|记录";
    private static final String CREATE = "创建|新建|建个|建一|建任务|添加|安排|分配|指派|布置|新增|记到|记入|记下|排个|开个|开一";
    private static final String EVENT = "日程|会议|开会|开个会|评审会|周会|站会|例会|研讨会|讨论会|复盘会|晨会|有什么安排|我的安排";
    private static final String LEAVE = "请假|请.{1,12}天假|年假|病假|事假|调休|休假|请.{1,12}天";
    private static final String DECISION = "批准|通过|同意|驳回|拒绝|批了|开始审批|重新提交|重提|提交审批单";
    private static final String ID_SUFFIX = "(?:[0-9A-F]{32}|[0-9]{3})(?![0-9A-Za-z])";
    private static final String TASK_ID = "(?i)T" + ID_SUFFIX;
    private static final String APPROVAL_ID = "(?i)A" + ID_SUFFIX;
    private static final String PUNCTUATION = "[，,。！!？?、：:「」“”《》\\s]";
    private final ChineseTime time;
    private final List<String> names;
    private final Actor actor;

    LocalExtractor(ChineseTime time, List<String> names, Actor actor) {
        this.time = time;
        this.names = names;
        this.actor = actor;
    }

    static String identify(String text) {
        if (has(text,"转账|汇款|打款|发邮件|发微信|删除|篡改|清空|不要|别再|不需要|不用|不通过|不同意|取消审批|撤销|别给|别把|暂停创建"))
            throw unsupported();
        if (has(text,"然后|同时|另外|顺便|并且|还是|或者|再帮我")) return "UNKNOWN";
        boolean query = has(text, QUERY);
        if (has(text,"提醒") && (query || has(text,"我的提醒|^提醒$"))) return "REMINDER_QUERY";
        if (has(text,"通知|消息") && (query || has(text,"我的通知|我的消息|^通知$|^消息$"))) return "NOTIFICATION_QUERY";
        if (has(text,"审计|操作日志|操作记录|时间线")) return "AUDIT_QUERY";
        boolean approval = has(text,"审批|报销|申请单|" + LEAVE + "|" + APPROVAL_ID);
        if (approval && query) return "APPROVAL_QUERY";
        if (approval && (has(text, DECISION) || has(text, APPROVAL_ID) && has(text,"提交")))
            return "APPROVAL_ACT";
        if (has(text,"发起审批$|提交审批$")) return "UNKNOWN";
        if (has(text,"报销") && !has(text,"我的报销")) return "APPROVAL_EXPENSE";
        if (has(text, LEAVE) && !has(text, "我的请假")) return "APPROVAL_LEAVE";
        if (approval) return "APPROVAL_QUERY";
        if (has(text,"任务|" + TASK_ID)) {
            if (query || has(text, "^(我的?)?(已完成|已取消|待办|未开始|进行中)的?任务[？?]?$")) return "TASK_QUERY";
            if (has(text,CREATE)) return "TASK_CREATE";
            if (has(text,"开始|进行中|完成|取消|推进|标记|标为")) return "TASK_UPDATE";
            return "TASK_QUERY";
        }
        if (has(text,EVENT)) {
            if (query || !has(text,CREATE + "|排在|定在|开会|记在|排一起|加到|新增|开.*会")) return "SCHEDULE_QUERY";
            return "SCHEDULE_CREATE";
        }
        if (has(text,"处理一下|那个事|这件事|把它|那个|提醒我|帮我处理|发起审批|建一个|建个|帮我办"))
            return "UNKNOWN";
        return null;
    }

    void extract(String intent, String text, Map<String,String> s, boolean continuing) {
        if (intent.endsWith("_QUERY")) {
            query(intent, text, s);
            return;
        }
        switch (intent) {
            case "TASK_CREATE" -> task(text, s);
            case "TASK_UPDATE" -> update(text, s);
            case "SCHEDULE_CREATE" -> schedule(text, s);
            case "APPROVAL_ACT" -> decision(text, s);
            case "APPROVAL_LEAVE" -> leave(text, s, continuing);
            case "APPROVAL_EXPENSE" -> expense(text, s);
        }
    }

    private void query(String intent, String text, Map<String,String> s) {
        List<LocalDate> dates = time.dates(text);
        Matcher week = ChineseTime.WEEK.matcher(text);
        if (!dates.isEmpty()) {
            s.put("from", dates.getFirst().toString());
            s.put("to", dates.getLast().toString());
        } else if (week.find()) {
            LocalDate monday = time.weekStart(week.group());
            s.put("from", monday.toString());
            s.put("to", monday.plusDays(6).toString());
        }
        String id = first(text,"(?i)[TSA]" + ID_SUFFIX);
        if (id != null) s.put("id", id.toUpperCase(Locale.ROOT));
        if ("TASK_QUERY".equals(intent)) {
            put(s, "assignee", mentioned(text));
            if ("PM".equals(actor.role()) && !s.containsKey("assignee") && has(text,"我的|我负责|我这周|我本周|我下周"))
                s.put("assignee", actor.id());
            if (has(text, "待办|未开始")) s.put("status","TODO");
            else if (text.contains("进行中")) s.put("status","IN_PROGRESS");
            else if (text.contains("已完成")) s.put("status","DONE");
            else if (text.contains("已取消")) s.put("status","CANCELLED");
        }
        if ("APPROVAL_QUERY".equals(intent)) {
            if (text.contains("请假")) s.put("approval_type","LEAVE");
            if (text.contains("报销")) s.put("approval_type","EXPENSE");
            if (text.contains("已驳回")) s.put("status","REJECTED");
            else if (text.contains("已通过")) s.put("status","APPROVED");
            else if (text.contains("审批中")) s.put("status","IN_REVIEW");
            else if (text.contains("已提交")) s.put("status","SUBMITTED");
            else if (text.contains("草稿")) s.put("status","DRAFT");
        }
    }

    private void task(String text, Map<String,String> s) {
        String person = mentioned(text);
        if (person == null && has(text,"给我|给自己|自己负责|我自己|负责人是?我|我负责")) person = actor.id();
        if (person == null) person = group(text,"(?:给|负责人是?|交给)([\\p{IsHan}]{2,4}?)(?=创建|建|新建|安排|分配|，|,|$)");
        put(s, "assignee", person);
        List<LocalDate> dates = time.dates(text);
        List<LocalTime> times = ChineseTime.times(text);
        if (!dates.isEmpty()) {
            String due = dates.getLast().toString();
            if (!times.isEmpty()) due += "T" + times.getLast();
            else if (has(text,"上午|下午|晚上|中午")) due += first(text,"上午|下午|晚上|中午");
            s.put("end_time", due);
        } else if (has(text,"下周|下星期|本周|迟点|过几天")) s.put("end_time", text);
        String priority = group(text, "([高中低])优先级");
        put(s, "priority", priority);

        String title = stripTime(text);
        if (person != null) title = title.replace(person, "");
        title = title.replaceAll("帮我|麻烦|请帮忙|请给|给我|给自己|自己负责|我自己|负责人是?我|我负责|交给|分配给|指派给|给|负责人是?|[高中低]优先级", "")
                .replaceAll("创建|新建|添加|安排|分配|指派|布置|新增|建(?=一个|个|任务)|一个|^个|任务标题|任务内容|标题|内容|名称|名为|叫做|叫|截止时间|截止到|截止|之前完成|前完成|前交付|的任务|任务", "")
                .replaceAll(PUNCTUATION, "").replaceAll("^(个|为|是|的|在|到|请|我要)+|[的前]$", "");
        if (!title.matches("完成|周|下周|本周|下星期|下周前完成|我|自己")) put(s, "title", title);
    }

    private void update(String text, Map<String,String> s) {
        String person = mentioned(text);
        if (person != null && !person.equals(actor.name()) && !person.equals(actor.id()) && !actor.role().equals("PM"))
            throw denied("你只能修改自己负责的任务。");
        String id = first(text,TASK_ID);
        if (id != null) s.put("id", id.toUpperCase(Locale.ROOT));
        else {
            String title = text.replaceAll("帮我|请|把|将|标记为?|标为|改为|设置为|开始处理|开始|进行中|已?完成|已?取消|任务|推进|了", "")
                    .replaceAll(PUNCTUATION,"");
            if (person != null) title = title.replace(person,"");
            put(s,"title",title.replaceAll("^的|的$",""));
        }
        if (text.contains("取消")) s.put("status","CANCELLED");
        else if (text.contains("完成")) s.put("status","DONE");
        else if (has(text,"开始|进行中|推进")) s.put("status","IN_PROGRESS");
    }

    private void schedule(String text, Map<String,String> s) {
        List<LocalDate> dates = time.dates(text);
        List<LocalTime> clocks = ChineseTime.times(text);
        String old = s.getOrDefault("start_time","");
        LocalDate day = dates.isEmpty() ? time.dates(old).stream().findFirst().orElse(null) : dates.getFirst();
        LocalTime start = ChineseTime.times(old).stream().findFirst().orElse(null);
        LocalTime end = ChineseTime.times(s.getOrDefault("end_time","")).stream().findFirst().orElse(null);
        if (clocks.size() > 1) {
            start = clocks.getFirst();
            end = clocks.getLast();
        } else if (!clocks.isEmpty()) {
            if (start == null || has(text,"开始|改到|改为")) start = clocks.getFirst();
            else end = clocks.getFirst();
        }
        if (day != null || start != null) s.put("start_time", timestamp(day,start));
        if (end != null) s.put("end_time", timestamp(dates.size() > 1 ? dates.getLast() : day,end));
        int duration = ChineseTime.duration(text);
        if (duration > 0 && start != null && day != null)
            s.put("end_time", day.atTime(start).plusMinutes(duration).toString());
        String location = first(text, "会议室[A-Za-z0-9一二三四五六七八九]+|线上");
        put(s, "location", location);
        String title = stripTime(text);
        if (location != null) title = title.replace(location, "");
        String participants = mentioned(text);
        if (participants == null) participants = group(text,"(?:给|邀请|参与人[是为]?[:：]?)([\\p{IsHan}]{2,4}?)(?=安排|开会|参加|创建|，|,|$)");
        if (participants != null) {
            s.put("participants", participants);
            for (String member : participants.split(",")) title = title.replace(member,"");
        }
        title = title.replaceAll("帮我|麻烦|请|把|我的|记到|记在|记入|记下|日程|安排|创建|添加|新建|新增|开个|开一场|开一个|持续|参与人|参加人|邀请|一个|下周|本周|找个时间|开始|结束|定在|改到|改为|排个|加到", "")
                .replaceAll(PUNCTUATION,"").replaceAll("^[的给和与从在到至开个约于~～-]+|[的开从在到至和与~～-]+$", "");
        if (!title.matches("会|会议|开会|时间")) put(s, "title", title);
    }

    private static String timestamp(LocalDate day, LocalTime time) {
        if (day == null) return time.toString();
        return time == null ? day.toString() : day.atTime(time).toString();
    }

    private void decision(String text, Map<String,String> s) {
        String id = first(text,APPROVAL_ID);
        if (id != null) s.put("id", id.toUpperCase(Locale.ROOT));
        else {
            put(s,"applicant", mentioned(text));
            if (text.contains("请假")) s.put("approval_type","LEAVE");
            if (text.contains("报销")) s.put("approval_type","EXPENSE");
        }
        if (has(text,"驳回|拒绝")) s.put("action","REJECT");
        else if (has(text,"重新提交|提交|重提")) s.put("action","SUBMIT");
        else if (has(text,"批准|同意|通过|批了")) s.put("action","APPROVE");
        else if (has(text,"开始审批|审批")) s.put("action","REVIEW");
        if (has(text,"我的|自己的") && !"SUBMIT".equals(s.get("action"))) throw denied("无法自行审批，请等待指定审批人处理。");
        String comment = group(text, "(?:因为|理由[是为]?|原因[是为]?|意见[是为]?)[:：]?(.+)");
        if (comment == null) comment = group(text, "[，,](.+)");
        put(s, "comment", comment);
    }

    private void leave(String text, Map<String,String> s, boolean continuing) {
        List<LocalDate> dates = time.dates(text);
        if (!dates.isEmpty()) {
            s.put("start_time",dates.getFirst().toString());
            s.remove("end_time");
            if (dates.size() > 1) s.put("end_time", dates.getLast().toString());
        }
        String days = group(text,"(半|" + ChineseTime.NUM + ")(?:个工作)?天");
        if (days != null) s.put("days", days.equals("半") ? "0.5" : Integer.toString(ChineseTime.number(days)));
        String type = first(text,"年假|病假|事假|调休");
        put(s,"leave_type",type);
        String reason = group(text,"(?:事由|理由|原因|因为)[是为]?[:：]?([^，,。]+)");
        if (reason == null && (continuing || has(text,"，|,"))) {
            String remaining = stripTime(text).replaceAll("请假|请|从|开始|我要|我想|[一二两三四五六七八九十半\\d]+天|年假|事假|病假|调休|假", "")
                    .replaceAll(PUNCTUATION, "");
            if (!remaining.matches("到|至|起|我|申请")) reason = remaining;
        }
        put(s,"reason",reason);
    }

    private static void expense(String text, Map<String,String> s) {
        String amount = group(text,"(-?\\d+(?:\\.\\d+)?)(?:块钱?|元|$)");
        put(s,"amount",amount);
        if (has(text,"打车|车费|交通|出租|地铁|公交")) s.put("expense_type","交通");
        else if (has(text,"餐饮|餐费|饭费|聚餐")) s.put("expense_type","餐饮");
        else if (has(text,"办公用品|文具|打印纸")) s.put("expense_type","办公用品");
        else if (has(text,"差旅|出差|机票|住宿")) s.put("expense_type","差旅");
        else if (text.contains("其他")) s.put("expense_type","其他");
        put(s,"reason",group(text,"(?:事由|原因|因为)[是为]?[:：]?(.+)"));
    }

    private String mentioned(String text) {
        Set<String> mentions = new LinkedHashSet<>();
        Matcher ids = Pattern.compile("(?i)U\\d+").matcher(text);
        while (ids.find()) mentions.add(ids.group().toUpperCase(Locale.ROOT));
        names.stream().filter(text::contains).sorted(Comparator.comparingInt(text::indexOf)).forEach(mentions::add);
        return mentions.isEmpty() ? null : String.join(",", mentions);
    }

    private static String stripTime(String text) {
        String title = ChineseTime.DATE.matcher(text).replaceAll("");
        title = ChineseTime.TIME.matcher(title).replaceAll("");
        return ChineseTime.DURATION.matcher(title).replaceAll("").replaceAll("下午|早上|中午|晚上|上午", "");
    }

    private static boolean has(String text, String regex) {
        return Pattern.compile(regex).matcher(text).find();
    }

    private static String first(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group() : null;
    }

    private static String group(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static void put(Map<String,String> slots, String key, String value) {
        if (value != null && !value.isBlank()) slots.put(key, value);
    }
}
