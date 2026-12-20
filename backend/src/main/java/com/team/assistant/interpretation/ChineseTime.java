package com.team.assistant.interpretation;

import com.team.assistant.BusinessException;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Calendar rules are evaluated against the injected business clock, including in replay tests. */
final class ChineseTime {
    static final String NUM = "[零一二两三四五六七八九十\\d]{1,3}";
    static final Pattern DATE = Pattern.compile(
            "今天|今日|明天|明日|后天|昨天|(?:本|这|下|上)?(?:周|星期|礼拜)[一二三四五六日天1-7]"
            + "|(?<![\\d:：])(?:(\\d{4})[年/-])?(\\d{1,2})[月/-](\\d{1,2})(?![\\d:：])[号日]?");
    static final Pattern TIME = Pattern.compile(
            "(凌晨|早上|上午|中午|下午|傍晚|晚上)?(" + NUM + ")(?:[:：](\\d{2})(?::00)?|[点时](半|一刻|三刻|" + NUM + "分?)?)");
    static final Pattern DURATION = Pattern.compile("(半|" + NUM + ")(?:个)?(小时|分钟)");
    static final Pattern WEEK = Pattern.compile("(上|本|这|下)(?:周|星期|礼拜)");
    private final Clock clock;

    ChineseTime(Clock clock) {
        this.clock = clock;
    }

    List<LocalDate> dates(String text) {
        LocalDate now = LocalDate.now(clock);
        List<LocalDate> result = new ArrayList<>();
        Matcher matcher = DATE.matcher(text);
        try {
            while (matcher.find()) {
                result.add(switch (matcher.group()) {
                    case "今天", "今日" -> now;
                    case "明天", "明日" -> now.plusDays(1);
                    case "后天" -> now.plusDays(2);
                    case "昨天" -> now.minusDays(1);
                    default -> {
                        if (matcher.group(2) != null) {
                            int year = matcher.group(1) == null ? now.getYear() : Integer.parseInt(matcher.group(1));
                            yield LocalDate.of(year, Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
                        }
                        String day = matcher.group();
                        char c = day.charAt(day.length() - 1);
                        int dow = c == '日' || c == '天' ? 7 : number(String.valueOf(c));
                        LocalDate date = weekStart(day).plusDays(dow - 1);
                        if (day.matches("^(周|星期|礼拜).*") && date.isBefore(now)) date = date.plusWeeks(1);
                        yield date;
                    }
                });
            }
        } catch (DateTimeException e) {
            throw invalid();
        }
        return result;
    }

    LocalDate weekStart(String week) {
        LocalDate today = LocalDate.now(clock);
        int offset = week.startsWith("下") ? 1 : week.startsWith("上") ? -1 : 0;
        return today.minusDays(today.getDayOfWeek().getValue() - 1).plusWeeks(offset);
    }

    static List<LocalTime> times(String text) {
        Matcher matcher = TIME.matcher(DATE.matcher(text).replaceAll(" "));
        List<LocalTime> result = new ArrayList<>();
        String period = "";
        try {
            while (matcher.find()) {
                if (matcher.group(1) != null) period = matcher.group(1);
                int hour = number(matcher.group(2));
                if (hour < 12 && (period.matches("下午|傍晚|晚上") || period.equals("中午") && hour < 6)) hour += 12;
                if (hour == 12 && period.equals("凌晨")) hour = 0;
                int minute = 0;
                if (matcher.group(3) != null) minute = Integer.parseInt(matcher.group(3));
                if (matcher.group(4) != null) {
                    minute = switch (matcher.group(4)) {
                        case "半" -> 30;
                        case "一刻" -> 15;
                        case "三刻" -> 45;
                        default -> number(matcher.group(4).replace("分", ""));
                    };
                }
                result.add(LocalTime.of(hour, minute));
            }
        } catch (DateTimeException e) {
            throw invalid();
        }
        return result;
    }

    static int number(String raw) {
        if (raw.matches("\\d+")) return Integer.parseInt(raw);
        String s = raw.replace('两', '二');
        int ten = s.indexOf('十');
        if (ten >= 0) {
            int tens = ten == 0 ? 1 : number(s.substring(0, ten));
            int ones = ten == s.length() - 1 ? 0 : number(s.substring(ten + 1));
            return tens * 10 + ones;
        }
        int value = 0;
        for (char c : s.toCharArray()) {
            int digit = "零一二三四五六七八九".indexOf(c);
            if (digit < 0) throw invalid();
            value = value * 10 + digit;
        }
        return value;
    }

    static int duration(String text) {
        Matcher m = DURATION.matcher(text);
        if (!m.find()) return 0;
        if (m.group(1).equals("半")) return 30;
        return number(m.group(1)) * (m.group(2).equals("小时") ? 60 : 1);
    }

    static BusinessException invalid() {
        return new BusinessException("INVALID_OPERATION", "时间格式无法识别，请检查日期和具体时刻。");
    }
}
