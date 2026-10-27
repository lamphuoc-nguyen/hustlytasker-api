package xyz.hustlytasker.notification.service;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Status automation v2 §11 (11-G4, owner 2026-10-04): how staff notices write times and money. The staff UI is English and
 * every time a person reads is Vietnam time, in an English format: {@code "04 Oct 2026, 14:35"}.
 */
public final class StaffNoticeText {

    /** The agency's zone (§11 "Giờ hiển thị là giờ Việt Nam"). */
    public static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    private StaffNoticeText() {
    }

    /** An instant, in Vietnam time: {@code "04 Oct 2026, 14:35"}. */
    public static String vietnamTime(Instant instant) {
        return instant == null ? "" : DATE_TIME.format(instant.atZone(VIETNAM));
    }

    /**
     * A server wall-clock value ({@code LocalDateTime.now(clock)}, a {@code timestamp} column) in Vietnam time. Production
     * runs with {@code TZ=UTC}, so the stored value is shifted by the server zone first.
     */
    public static String vietnamTime(LocalDateTime serverWallTime, ZoneId serverZone) {
        return serverWallTime == null ? "" : vietnamTime(serverWallTime.atZone(serverZone).toInstant());
    }

    /**
     * A value that is ALREADY Vietnam wall time (a task deadline is stored as typed) — printed unshifted. A date-only
     * deadline (exactly 00:00) reads "end of 05 Oct 2026", as the deadline rules treat it.
     */
    public static String vietnamWallTime(LocalDateTime vietnamWallTime) {
        if (vietnamWallTime == null) {
            return "";
        }
        if (vietnamWallTime.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) {
            return "end of " + DATE.format(vietnamWallTime);
        }
        return DATE_TIME.format(vietnamWallTime);
    }

    /** {@code "1.500.000 đ"}; {@code null} when there is no amount. */
    public static String vnd(BigDecimal amount) {
        return money(amount, "VND");
    }

    /**
     * An amount in its currency, the way the task's pay is agreed (V64 {@code editorCurrency}/{@code editorAmount}):
     * {@code "1,250.5 USD"}, {@code "1.500.000 đ"}; {@code null} when there is no amount. A blank code reads as the dong.
     *
     * <p>QA S5 (BUG-S5-009): the dong is written the way the whole app writes it (owner decision 2026-10-20) — whole
     * units, dots every three, then " đ". The completion notice and the Notification log used to read
     * "Your wage for this task: 1,000,000 VND.": the right amount in a format that appears nowhere else on screen.
     */
    public static String money(BigDecimal amount, String currencyCode) {
        if (amount == null) {
            return null;
        }
        String code = currencyCode == null || currencyCode.isBlank() ? "VND" : currencyCode.trim().toUpperCase(Locale.ROOT);
        if ("VND".equals(code)) {
            DecimalFormatSymbols dong = DecimalFormatSymbols.getInstance(Locale.ENGLISH);
            dong.setGroupingSeparator('.');
            return new DecimalFormat("#,##0", dong).format(amount.setScale(0, java.math.RoundingMode.HALF_UP)) + " đ";
        }
        DecimalFormat format = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.ENGLISH));
        return format.format(amount) + " " + code;
    }

    /** "v3", or "a new version" when the number is unknown. */
    public static String version(Integer versionNumber) {
        return versionNumber == null ? "a new version" : "v" + versionNumber;
    }

    /** "Version 3" (sentence start), or "A new version". */
    public static String versionTitle(Integer versionNumber) {
        return versionNumber == null ? "A new version" : "Version " + versionNumber;
    }

    /** {@code "Editor title"} in quotes, the way notices name a task. */
    public static String quoted(String text) {
        return "\"" + (text == null ? "" : text) + "\"";
    }
}
