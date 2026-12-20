package com.team.assistant.domain;

import com.team.assistant.BusinessException;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LeavePeriodTest {
    @Test void countsWorkdaysAndRejectsUnsupportedDurations() {
        var friday = LocalDate.of(2026, 12, 18);
        assertEquals(friday, LeavePeriod.lastDay(friday, new BigDecimal("0.5")));
        assertEquals(friday, LeavePeriod.lastDay(friday, BigDecimal.ONE));
        assertEquals(friday.plusDays(3), LeavePeriod.lastDay(friday, BigDecimal.TWO));
        assertThrows(BusinessException.class, () -> LeavePeriod.lastDay(friday.plusDays(1), BigDecimal.ONE));
        for (String invalid : new String[]{"0", "-1", "0.25", "1.5", "367"}) {
            assertThrows(BusinessException.class, () -> LeavePeriod.checkDays(new BigDecimal(invalid)));
        }
    }
}
