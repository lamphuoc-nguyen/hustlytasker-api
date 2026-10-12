package xyz.hustlytasker.payroll.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Payroll period round A — English period names and the "next period" suggestion (plan §2.1, §10.1). */
class PayrollPeriodNamesTest {

    @Test
    void monthName_isEnglishWhateverTheLocale() {
        assertEquals("September 2026", PayrollPeriodNames.monthName(YearMonth.of(2026, 9)));
        assertEquals("January 2027", PayrollPeriodNames.monthName(YearMonth.of(2027, 1)));
    }

    @Test
    void monthOf_prefersTheLegacyCycle_thenTheCreationMonth() {
        PayrollPeriod legacy = PayrollPeriod.builder().legacyMonth(9).legacyYear(2026).build();
        legacy.setCreatedAt(LocalDateTime.of(2026, 10, 12, 4, 0));
        assertEquals(YearMonth.of(2026, 9), PayrollPeriodNames.monthOf(legacy));

        PayrollPeriod created = PayrollPeriod.builder().build();
        created.setCreatedAt(LocalDateTime.of(2026, 10, 31, 23, 59));
        assertEquals(YearMonth.of(2026, 10), PayrollPeriodNames.monthOf(created));

        PayrollPeriod invalidLegacy = PayrollPeriod.builder().legacyMonth(13).legacyYear(2026).build();
        invalidLegacy.setCreatedAt(LocalDateTime.of(2026, 10, 1, 0, 0));
        assertEquals(YearMonth.of(2026, 10), PayrollPeriodNames.monthOf(invalidLegacy));

        assertNull(PayrollPeriodNames.monthOf(PayrollPeriod.builder().build()));
    }

    @Test
    void suggestNext_isTheMonthAfterTheNewestPeriod_skippingTakenNames() {
        PayrollPeriod october = PayrollPeriod.builder().legacyMonth(10).legacyYear(2026).build();
        assertEquals("November 2026", PayrollPeriodNames.suggestNext(october, YearMonth.of(2026, 10), name -> false));

        PayrollPeriod december = PayrollPeriod.builder().legacyMonth(12).legacyYear(2026).build();
        assertEquals("January 2027", PayrollPeriodNames.suggestNext(december, YearMonth.of(2026, 10), name -> false));

        Set<String> taken = Set.of("november 2026", "december 2026");
        assertEquals("January 2027", PayrollPeriodNames.suggestNext(october, YearMonth.of(2026, 10),
                name -> taken.contains(name.toLowerCase())));

        assertEquals("October 2026", PayrollPeriodNames.suggestNext(null, YearMonth.of(2026, 10), name -> false),
                "no period yet: the current month");
        PayrollPeriod period1 = PayrollPeriod.builder().name(PayrollPeriodNames.LEGACY_WITHOUT_CYCLE).build();
        period1.setCreatedAt(LocalDateTime.of(2026, 10, 12, 4, 0));
        assertEquals("November 2026", PayrollPeriodNames.suggestNext(period1, YearMonth.of(2026, 12), name -> false),
                "a legacy 'Period 1' counts from its creation month");
    }
}
