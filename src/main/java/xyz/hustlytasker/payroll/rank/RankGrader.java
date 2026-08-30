package xyz.hustlytasker.payroll.rank;

/**
 * D8 — the {@code errorRate -> letter} function. **The thresholds below are a PLACEHOLDER**, chosen via
 * {@code AskUserQuestion} 2026-08-30 as the "recommended default" option specifically because no real
 * cycle's error-rate spread has been looked at yet (D8's own words: "No diagram, no table and no line of
 * Java says which errorRate threshold produces which letter... must land as a written table, not a magic
 * number inside a service"). This class IS that written table — but it is provisional, not a product
 * decision confirmed against real data. Do not remove this notice when the thresholds are revisited.
 *
 * <p><b>Not wired to write a real letter anywhere yet.</b> Per D8's Chốt, every {@code MonthlyRank} row
 * {@code calculateMonthlyBonus} creates still gets {@code rank = "UNRANKED"} regardless of what this
 * function returns — {@link #grade(double)}'s only current caller logs the would-be distribution
 * ({@code PayrollBonusService}), so a wrong threshold here changes a log line, not who can be assigned
 * work. Turning letters on for real is a separate, later change (D8: "made after Giai đoạn D").
 *
 * <p>{@code errorRate} is a PERCENTAGE ({@code totalPenalty * 100.0 / totalTasks}, 0 if
 * {@code totalTasks == 0}), matching {@code MonthlyRank.errorRate} (double precision).
 */
public final class RankGrader {

    private RankGrader() {
    }

    public static final double S_MAX_EXCLUSIVE = 2.0;
    public static final double A_MAX_EXCLUSIVE = 5.0;
    public static final double B_MAX_EXCLUSIVE = 10.0;
    public static final double C_MAX_EXCLUSIVE = 20.0;

    public static final String S = "S";
    public static final String A = "A";
    public static final String B = "B";
    public static final String C = "C";
    public static final String D = "D";

    public static String grade(double errorRatePercent) {
        if (errorRatePercent < S_MAX_EXCLUSIVE) {
            return S;
        }
        if (errorRatePercent < A_MAX_EXCLUSIVE) {
            return A;
        }
        if (errorRatePercent < B_MAX_EXCLUSIVE) {
            return B;
        }
        if (errorRatePercent < C_MAX_EXCLUSIVE) {
            return C;
        }
        return D;
    }

    public static double errorRateOf(int totalPenalty, int totalTasks) {
        return totalTasks == 0 ? 0d : (totalPenalty * 100.0) / totalTasks;
    }
}
