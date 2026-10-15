package xyz.hustlytasker.common.exception;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Round E (owner decision 2026-10-13, BAO-CAO-KY-LUONG.md §8 question 3 = B): obsolete error codes are removed from the code,
 * and their numbers are never given to another error — an old client (web build, mobile app, MCP script) that still knows a
 * retired number must never read a new meaning into it.
 *
 * <p>Retired: 1106 {@code WORKSPACE_ROLLOVER_INVALID_CYCLE} (Roll over, gone with payroll periods), 1132
 * {@code TASK_ASSIGNEE_RANK_BLOCKED} (the rank D guard, gone with the A-D grade), 1246 {@code ERROR_LOG_NOT_FOUND} (the error
 * log, gone with penalty points), 1610 {@code PAYROLL_PERIOD_TASK_INVOICED} (the round-D rule "a task on a client invoice keeps
 * the invoice's period", removed by owner Q1=B: pay and invoice are independent). Add a number here whenever a code is removed.
 */
class ErrorCodeRetiredNumbersTest {

    static final Set<Integer> RETIRED = Set.of(1106, 1132, 1246, 1610);

    static final Set<String> RETIRED_NAMES = Set.of(
            "WORKSPACE_ROLLOVER_INVALID_CYCLE", "TASK_ASSIGNEE_RANK_BLOCKED", "ERROR_LOG_NOT_FOUND",
            "PAYROLL_PERIOD_TASK_INVOICED");

    @Test
    void noErrorCodeUsesARetiredNumber() {
        List<ErrorCode> reused = Arrays.stream(ErrorCode.values()).filter(c -> RETIRED.contains(c.getCode())).toList();
        assertEquals(List.of(), reused);
    }

    @Test
    void theRetiredNamesAreGone() {
        List<String> back = Arrays.stream(ErrorCode.values()).map(Enum::name).filter(RETIRED_NAMES::contains).toList();
        assertEquals(List.of(), back);
    }
}
