package xyz.hustlytasker.payroll.util;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.1, §4.5) — the advisory-lock key of one period, for
 * {@code PayrollPeriodRepository.acquireAdvisoryLock}. Lock, Unlock, Close, Record payment, Revert payment and adjustments of a
 * period take it first thing in their transaction, so none of them interleave (plan §5 M2: two tabs locking at once).
 * Prefixed like every advisory key of the project ({@code hashtext} is one 32-bit space shared by all of them).
 */
public final class PayrollPeriodLocks {

    private static final String PREFIX = "payroll:period:";

    private PayrollPeriodLocks() {
    }

    public static String key(String payrollPeriodId) {
        return PREFIX + payrollPeriodId;
    }
}
