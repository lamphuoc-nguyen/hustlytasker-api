package xyz.hustlytasker.payroll.util;

import xyz.hustlytasker.payroll.entity.PayrollPeriod;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Payroll period round A — period names (KE-HOACH-KY-LUONG §2.1, §10.1; extra decision 2026-10-12): the UI is English, so a
 * month reads "September 2026" — the same names V80 gave legacy periods. A name is only a label; the owner renames freely.
 */
public final class PayrollPeriodNames {

    /** V80's name of a legacy workspace without a cycle. */
    public static final String LEGACY_WITHOUT_CYCLE = "Period 1";

    /** Upper bound of {@link #suggestNext}'s search for a free name (one per month: years of periods). */
    private static final int MAX_SUGGESTION_STEPS = 240;

    private PayrollPeriodNames() {
    }

    /** "September 2026" — English month name, whatever the server locale. */
    public static String monthName(YearMonth month) {
        return month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month.getYear();
    }

    /**
     * The month a period stands for: its legacy cycle when it has one, else the month it was created in (app time zone,
     * the clock every LocalDateTime of the app uses).
     */
    public static YearMonth monthOf(PayrollPeriod period) {
        if (period.getLegacyMonth() != null && period.getLegacyYear() != null
                && period.getLegacyMonth() >= 1 && period.getLegacyMonth() <= 12) {
            return YearMonth.of(period.getLegacyYear(), period.getLegacyMonth());
        }
        LocalDateTime createdAt = period.getCreatedAt() != null ? period.getCreatedAt() : period.getOpenedAt();
        return createdAt != null ? YearMonth.from(createdAt) : null;
    }

    /**
     * The suggested name of a new period: the month after the newest period's month ({@link #monthOf}), or
     * {@code currentMonth} when the workspace has no period yet (or the newest one has no month). Skips forward past names
     * already taken ({@code taken} compares ignoring case, like the V80 unique index).
     */
    public static String suggestNext(PayrollPeriod newest, YearMonth currentMonth, Predicate<String> taken) {
        YearMonth base = newest != null ? monthOf(newest) : null;
        YearMonth candidate = base != null ? base.plusMonths(1) : currentMonth;
        for (int step = 0; step < MAX_SUGGESTION_STEPS; step++) {
            String name = monthName(candidate);
            if (!taken.test(name)) {
                return name;
            }
            candidate = candidate.plusMonths(1);
        }
        return monthName(candidate);
    }
}
