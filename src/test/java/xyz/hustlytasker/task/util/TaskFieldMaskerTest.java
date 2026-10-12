package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/**
 * G4 + B5: field-level authorization — `jobPriceUSD` (giá khách) và `profitVND` chỉ admin được thấy.
 * Dạng guard này chưa từng có ở F01/F02/F03 (mọi guard trước đều ở mức endpoint), và một endpoint
 * quên mask là lộ giá khách — nên masker phải đúng ở cả 2 overload.
 *
 * C1-mask (audit F05 2026-08-19): `framePassword`/`frameUsername` là credential Frame.io, chỉ admin
 * hoặc chính assignee HIỆN TẠI của task được thấy — trước bản vá này {@code getTask} trả nguyên 2
 * field đó cho mọi MEMBER của workspace, kể cả người không liên quan đến task.
 *
 * OPEN_ITEMS H3 (đóng F13 Giai đoạn E, 2026-08-30): `wageVND` join cùng nhóm che với credential —
 * trước bản vá này mọi MEMBER đọc được tiền công của MỌI editor khác trong cùng workspace.
 */
class TaskFieldMaskerTest {

    private TaskResponse detail() {
        return TaskResponse.builder()
                .id("t1")
                .jobPriceUSD(new BigDecimal("120.00"))
                .profitVND(new BigDecimal("1500000"))
                .wageVND(new BigDecimal("800000"))
                .framePassword("s3cr3t")
                .frameUsername("frame_login")
                .build();
    }

    private TaskListItemResponse listItem() {
        return TaskListItemResponse.builder()
                .id("t1")
                .jobPriceUSD(new BigDecimal("120.00"))
                .profitVND(new BigDecimal("1500000"))
                .wageVND(new BigDecimal("500000"))
                .assigneeId("editor-1")
                .build();
    }

    @Test
    void nonAdminLosesClientPriceAndProfitOnDetail() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), false, false);
        assertNull(masked.getJobPriceUSD());
        assertNull(masked.getProfitVND());
    }

    @Test
    void nonAdminLosesClientPriceAndProfitOnListItem() {
        TaskListItemResponse masked = TaskFieldMasker.mask(listItem(), false);
        assertNull(masked.getJobPriceUSD());
        assertNull(masked.getProfitVND());
    }

    @Test
    void adminKeepsEveryField() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), true, false);
        assertEquals(new BigDecimal("120.00"), masked.getJobPriceUSD());
        assertEquals(new BigDecimal("1500000"), masked.getProfitVND());
        assertEquals("s3cr3t", masked.getFramePassword());
        assertEquals("frame_login", masked.getFrameUsername());
        assertEquals(new BigDecimal("800000"), masked.getWageVND());
    }

    @Test
    void maskingDoesNotTouchOtherFields() {
        // Chỉ jobPriceUSD/profitVND/framePassword/frameUsername/wageVND bị che, và chỉ khi non-owner —
        // mask nhầm sang field khác (vd id) thì mọi caller đều mất luôn thông tin hợp lệ.
        TaskResponse masked = TaskFieldMasker.mask(detail(), false, true);
        assertEquals("t1", masked.getId());
    }

    @Test
    void nonAdminNonOwnerLosesFrameCredentials() {
        // Ca lỗ hổng thật: MEMBER của workspace nhưng KHÔNG phải assignee của task này.
        TaskResponse masked = TaskFieldMasker.mask(detail(), false, false);
        assertNull(masked.getFramePassword());
        assertNull(masked.getFrameUsername());
    }

    @Test
    void nonAdminOwnerKeepsFrameCredentials() {
        // Editor đang thật sự làm task này (assignee) vẫn phải đăng nhập được Frame.io.
        TaskResponse masked = TaskFieldMasker.mask(detail(), false, true);
        assertEquals("s3cr3t", masked.getFramePassword());
        assertEquals("frame_login", masked.getFrameUsername());
    }

    @Test
    void nonAdminNonOwnerLosesWageVND() {
        // H3: MEMBER của workspace nhưng KHÔNG phải assignee của task này không được thấy tiền công
        // của editor khác.
        TaskResponse masked = TaskFieldMasker.mask(detail(), false, false);
        assertNull(masked.getWageVND());
    }

    @Test
    void nonAdminOwnerKeepsOwnWageVND() {
        // Editor đang thật sự làm task này vẫn phải thấy mình được trả bao nhiêu.
        TaskResponse masked = TaskFieldMasker.mask(detail(), false, true);
        assertEquals(new BigDecimal("800000"), masked.getWageVND());
    }

    @Test
    void listItemPricingIsAdminOnlyExceptTheEditorsOwnPay() {
        TaskListItemResponse admin = TaskFieldMasker.mask(listItem(), true, "someone");
        assertEquals(new BigDecimal("120.00"), admin.getJobPriceUSD());
        assertEquals(new BigDecimal("500000"), admin.getWageVND());

        TaskListItemResponse ownEditor = TaskFieldMasker.mask(listItem(), false, "editor-1");
        assertNull(ownEditor.getJobPriceUSD());
        assertNull(ownEditor.getProfitVND());
        assertEquals(new BigDecimal("500000"), ownEditor.getWageVND());

        TaskListItemResponse otherMember = TaskFieldMasker.mask(listItem(), false, "editor-2");
        assertNull(otherMember.getWageVND());

        // Caller unknown (two-argument overload): a non-admin sees no money at all.
        assertNull(TaskFieldMasker.mask(listItem(), false).getWageVND());
    }

    @Test
    void nullResponseStaysNull() {
        assertNull(TaskFieldMasker.mask((TaskResponse) null, false, false));
        assertNull(TaskFieldMasker.mask((TaskListItemResponse) null, true));
    }
}
