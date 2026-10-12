package xyz.hustlytasker.payroll.entity;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1) — {@code "PayrollPeriod".status}, stored as text (V80 CHECK).
 *
 * <ul>
 *   <li>{@link #OPEN} — tasks join and leave freely, money is edited freely, figures are read live from the tasks.</li>
 *   <li>{@link #LOCKED} — "Calculate bonuses": the completed tasks were snapshotted into {@code PayrollPeriodItem} and the
 *       bonuses computed. No money edit, no period change, no Completed/reopen/cancel of its tasks (1197). Unlock
 *       ("Revert bonuses") only while no {@code Payroll} row is PAID (1357).</li>
 *   <li>{@link #CLOSED} — final, never reopened. Late payments are still recorded (from the snapshot); task changes are
 *       allowed again but only show up as discrepancies (Q2=A).</li>
 * </ul>
 */
public enum PayrollPeriodStatus {
    OPEN,
    LOCKED,
    CLOSED;

    /** LOCKED or CLOSED: the snapshot exists and is what payroll reads. */
    public boolean isLockedOrClosed() {
        return this != OPEN;
    }
}
