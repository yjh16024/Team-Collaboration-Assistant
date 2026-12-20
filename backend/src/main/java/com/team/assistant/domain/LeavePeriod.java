package com.team.assistant.domain;

import com.team.assistant.BusinessException;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Count Monday through Friday, including the requested starting date. */
public final class LeavePeriod {
    private LeavePeriod() {}

    public static void checkDays(BigDecimal days) {
        if (days.signum() <= 0 || days.compareTo(BigDecimal.valueOf(366)) > 0
                || days.stripTrailingZeros().scale() > 0 && days.compareTo(BigDecimal.valueOf(0.5)) != 0) {
            throw new BusinessException("INVALID_OPERATION", "请假天数应为半天或不超过 366 的整数天。");
        }
    }

    public static LocalDate lastDay(LocalDate first, BigDecimal days) {
        checkDays(days);
        if (first.getDayOfWeek().getValue() > 5) {
            throw new BusinessException("INVALID_OPERATION", "请从工作日开始请假。");
        }
        var last = first;
        for (int left = days.intValue() - 1; left > 0;) {
            last = last.plusDays(1);
            if (last.getDayOfWeek().getValue() <= 5) left--;
        }
        return last;
    }
}
