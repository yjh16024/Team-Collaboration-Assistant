package com.team.assistant.workflow;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import com.team.assistant.ChangeLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

record WorkflowStore(JdbcTemplate jdbc, ChangeLog log, Clock clock) {
    List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            var meta = rs.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                Object value = rs.getObject(i);
                if (value instanceof Timestamp stamp) value = stamp.toLocalDateTime();
                row.put(meta.getColumnLabel(i).toLowerCase(Locale.ROOT), value);
            }
            return row;
        }, args);
    }

    Map<String, Object> one(String sql, Object... args) {
        var result = rows(sql, args);
        if (result.isEmpty()) throw invalid("未找到对应记录，请核对编号或名称。");
        if (result.size() > 1) throw new BusinessException("AMBIGUOUS", "匹配到多条记录，请指定编号。");
        return result.getFirst();
    }

    String member(String name) {
        var ids = jdbc.queryForList("SELECT id FROM team_member WHERE id=? OR name=?", String.class, name, name);
        if (ids.size() != 1) throw new BusinessException("AMBIGUOUS", "无法唯一确定成员，请提供正确的姓名或工号。");
        return ids.getFirst();
    }

    static void permission(boolean allowed) {
        if (!allowed) throw new BusinessException("PERMISSION_DENIED", "当前用户没有权限执行该操作。");
    }

    static void requireMember(Actor actor) {
        permission(Set.of("RM", "PM").contains(actor.role()));
    }

    static void checkVersion(Map<String, Object> row, Map<String, String> slots) {
        if (slots.containsKey("version") && !row.get("version").toString().equals(slots.get("version"))) {
            throw new BusinessException("STALE_VERSION", "记录已变更，请刷新后重试。");
        }
    }

    static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
    }

    static BusinessException invalid(String message) {
        return new BusinessException("INVALID_OPERATION", message);
    }

    static String required(Map<String, String> slots, String field) {
        var value = slots.get(field);
        if (value == null || value.isBlank()) throw invalid("缺少必填参数 " + field);
        return value.strip();
    }

    static String text(String input, int max) {
        if (input != null && (input.isBlank() || input.length() > max)) throw invalid("文本为空或超过长度限制。");
        return input == null ? null : input.strip();
    }

    static LocalDateTime time(String raw) {
        if (raw == null) return null;
        try {
            var value = LocalDateTime.parse(raw).withNano(0);
            if (value.getYear() < 1000 || value.getYear() > 9999) throw invalid("年份超出支持范围。");
            return value;
        } catch (DateTimeParseException e) {
            throw invalid("时间格式错误，请提供日期和时刻。");
        }
    }

    // Date-only upper bounds include that calendar day. Explicit timestamps are exclusive.
    static LocalDateTime bound(String raw, boolean upper) {
        if (raw.length() != 10) return time(raw);
        try {
            return LocalDate.parse(raw).plusDays(upper ? 1 : 0).atStartOfDay();
        } catch (DateTimeParseException e) {
            throw invalid("无效日期。");
        }
    }

    final class Query {
        private final StringBuilder sql;
        private final List<Object> args = new ArrayList<>();

        Query(String select, Map<String, String> slots) {
            sql = new StringBuilder(select).append(" WHERE deleted=FALSE");
            if (slots.containsKey("id")) filter("id=?", slots.get("id"));
        }

        Query filter(String condition, Object... values) {
            sql.append(" AND (").append(condition).append(")");
            Collections.addAll(args, values);
            return this;
        }

        Query dates(Map<String, String> slots, String start, String end) {
            if (slots.containsKey("from")) {
                filter(end + (start.equals(end) ? ">=?" : ">?"), bound(slots.get("from"), false));
            }
            if (slots.containsKey("to")) filter(start + "<?", bound(slots.get("to"), true));
            return this;
        }

        List<Map<String, Object>> list(String order) {
            return rows(sql + " ORDER BY " + order, args.toArray());
        }
    }
}
