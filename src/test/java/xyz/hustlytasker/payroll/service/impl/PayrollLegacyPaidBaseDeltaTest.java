package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.payroll.entity.Payroll;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Review fix (ka-final, plan §3.5) — the Salary page flags a LEGACY PAID row (no computedBase: recorded before payroll
 * periods, its base typed in by the admin) whose base differs from the rebuilt snapshot's: {@code legacyPaidBaseDelta} =
 * snapshot base − paid base. Payments recorded by the period flow carry their computedBase and are never flagged.
 */
class PayrollLegacyPaidBaseDeltaTest {

    private static Payroll paid(String baseSalary, String computedBase) {
        return Payroll.builder().status(Payroll.STATUS_PAID).baseSalary(new BigDecimal(baseSalary))
                .computedBase(computedBase != null ? new BigDecimal(computedBase) : null).build();
    }

    @Test
    void legacyPaidRow_snapshotHoldsMore_isFlaggedWithTheDifference() {
        assertEquals(new BigDecimal("60"),
                PayrollQueryServiceImpl.legacyPaidBaseDelta(paid("150.000", null), true, new BigDecimal("210")));
        assertEquals(new BigDecimal("-50"),
                PayrollQueryServiceImpl.legacyPaidBaseDelta(paid("200", null), true, new BigDecimal("150")));
    }

    @Test
    void notFlagged_whenEqual_notLegacy_notASnapshot_orNotPaid() {
        assertNull(PayrollQueryServiceImpl.legacyPaidBaseDelta(paid("150.000000", null), true, new BigDecimal("150")));
        assertNull(PayrollQueryServiceImpl.legacyPaidBaseDelta(paid("150", "150"), true, new BigDecimal("210")),
                "a payment of the period flow (computedBase set) is not legacy");
        assertNull(PayrollQueryServiceImpl.legacyPaidBaseDelta(paid("150", null), false, new BigDecimal("210")));
        assertNull(PayrollQueryServiceImpl.legacyPaidBaseDelta(null, true, new BigDecimal("210")));
    }
}
