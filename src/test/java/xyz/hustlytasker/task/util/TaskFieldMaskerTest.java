package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.scope.MoneyVisibility;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * G4 + B5: field-level authorization of a task's money. Video review R2 (SPEC.md §2.1.3): money is its own permission
 * (VIEW_MONEY, per project or the whole workspace), no longer "workspace admin".
 *
 * <ul>
 *   <li>Client money ({@code jobPriceUSD}, {@code profitVND}, {@code clientPrice}, {@code exchangeRate}): only where VIEW_MONEY
 *       covers the task's project.</li>
 *   <li>Editor pay ({@code wageVND}, {@code value}, {@code editorAmount}): the same, or the viewer's own task (OPEN_ITEMS H3).</li>
 *   <li>C1-mask (audit F05 2026-08-19): {@code framePassword}/{@code frameUsername} — not money, unchanged: a workspace admin or
 *       the task's CURRENT assignee.</li>
 * </ul>
 */
class TaskFieldMaskerTest {

    private static final int PROJECT_A = 10;
    private static final int PROJECT_B = 20;

    private TaskResponse detail() {
        return TaskResponse.builder()
                .id("t1")
                .clientId(PROJECT_A)
                .assigneeId("editor-1")
                .jobPriceUSD(new BigDecimal("120.00"))
                .profitVND(new BigDecimal("1500000"))
                .clientPrice(new BigDecimal("120.00"))
                .exchangeRate(new BigDecimal("25000"))
                .wageVND(new BigDecimal("800000"))
                .value(new BigDecimal("800000"))
                .editorAmount(new BigDecimal("800000"))
                .framePassword("s3cr3t")
                .frameUsername("frame_login")
                .build();
    }

    private TaskListItemResponse listItem() {
        return TaskListItemResponse.builder()
                .id("t1")
                .clientId(PROJECT_A)
                .jobPriceUSD(new BigDecimal("120.00"))
                .profitVND(new BigDecimal("1500000"))
                .clientPrice(new BigDecimal("120.00"))
                .exchangeRate(new BigDecimal("25000"))
                .wageVND(new BigDecimal("500000"))
                .editorAmount(new BigDecimal("500000"))
                .assigneeId("editor-1")
                .build();
    }

    @Test
    void noMoneyLosesClientMoneyAndOtherPeoplesPayOnDetail() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), MoneyVisibility.none("someone"), true);
        assertNull(masked.getJobPriceUSD());
        assertNull(masked.getProfitVND());
        assertNull(masked.getClientPrice());
        assertNull(masked.getExchangeRate());
        assertNull(masked.getWageVND());
        assertNull(masked.getValue());
        assertNull(masked.getEditorAmount());
        // An admin without money still logs into Frame.io: credentials are not money.
        assertEquals("s3cr3t", masked.getFramePassword());
    }

    @Test
    void workspaceMoneyKeepsEveryField() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), MoneyVisibility.workspace("someone"), true);
        assertEquals(new BigDecimal("120.00"), masked.getJobPriceUSD());
        assertEquals(new BigDecimal("1500000"), masked.getProfitVND());
        assertEquals(new BigDecimal("800000"), masked.getWageVND());
        assertEquals(new BigDecimal("800000"), masked.getValue());
        assertEquals("s3cr3t", masked.getFramePassword());
        assertEquals("frame_login", masked.getFrameUsername());
    }

    @Test
    void projectMoneyCoversOnlyItsProjects() {
        TaskResponse inA = TaskFieldMasker.mask(detail(), MoneyVisibility.projects("someone", Set.of(PROJECT_A)), false);
        assertEquals(new BigDecimal("120.00"), inA.getJobPriceUSD());
        assertEquals(new BigDecimal("800000"), inA.getWageVND());

        TaskResponse notInB = TaskFieldMasker.mask(detail(), MoneyVisibility.projects("someone", Set.of(PROJECT_B)), false);
        assertNull(notInB.getJobPriceUSD());
        assertNull(notInB.getWageVND());
    }

    @Test
    void maskingDoesNotTouchOtherFields() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), MoneyVisibility.none("editor-1"), false);
        assertEquals("t1", masked.getId());
        assertEquals(PROJECT_A, masked.getClientId());
    }

    @Test
    void nonAdminNonAssigneeLosesFrameCredentials() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), MoneyVisibility.workspace("editor-2"), false);
        assertNull(masked.getFramePassword());
        assertNull(masked.getFrameUsername());
    }

    @Test
    void assigneeKeepsFrameCredentialsAndOwnPayButNotClientMoney() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), MoneyVisibility.none("editor-1"), false);
        assertEquals("s3cr3t", masked.getFramePassword());
        assertEquals("frame_login", masked.getFrameUsername());
        assertEquals(new BigDecimal("800000"), masked.getWageVND());
        assertEquals(new BigDecimal("800000"), masked.getValue());
        assertNull(masked.getJobPriceUSD());
        assertNull(masked.getProfitVND());
    }

    @Test
    void otherMemberLosesPay() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), MoneyVisibility.none("editor-2"), false);
        assertNull(masked.getWageVND());
        assertNull(masked.getValue());
        assertNull(masked.getEditorAmount());
    }

    @Test
    void listItemFollowsTheSameRule() {
        TaskListItemResponse withMoney = TaskFieldMasker.mask(listItem(), MoneyVisibility.workspace("someone"));
        assertEquals(new BigDecimal("120.00"), withMoney.getJobPriceUSD());
        assertEquals(new BigDecimal("500000"), withMoney.getWageVND());

        TaskListItemResponse ownEditor = TaskFieldMasker.mask(listItem(), MoneyVisibility.none("editor-1"));
        assertNull(ownEditor.getJobPriceUSD());
        assertNull(ownEditor.getProfitVND());
        assertNull(ownEditor.getClientPrice());
        assertNull(ownEditor.getExchangeRate());
        assertEquals(new BigDecimal("500000"), ownEditor.getWageVND());

        TaskListItemResponse otherMember = TaskFieldMasker.mask(listItem(), MoneyVisibility.none("editor-2"));
        assertNull(otherMember.getWageVND());
        assertNull(otherMember.getEditorAmount());
    }

    @Test
    void nullMoneyFailsClosed() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), null, true);
        assertNull(masked.getJobPriceUSD());
        assertNull(masked.getWageVND());
        assertNull(TaskFieldMasker.mask(listItem(), null).getWageVND());
    }

    @Test
    void nullResponseStaysNull() {
        assertNull(TaskFieldMasker.mask((TaskResponse) null, MoneyVisibility.none("x"), false));
        assertNull(TaskFieldMasker.mask((TaskListItemResponse) null, MoneyVisibility.none("x")));
    }
}
