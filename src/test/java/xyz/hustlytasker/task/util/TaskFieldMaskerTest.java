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
 */
class TaskFieldMaskerTest {

    private TaskResponse detail() {
        return TaskResponse.builder()
                .id("t1")
                .jobPriceUSD(new BigDecimal("120.00"))
                .profitVND(new BigDecimal("1500000"))
                .wageVND(new BigDecimal("800000"))
                .build();
    }

    private TaskListItemResponse listItem() {
        return TaskListItemResponse.builder()
                .id("t1")
                .jobPriceUSD(new BigDecimal("120.00"))
                .profitVND(new BigDecimal("1500000"))
                .build();
    }

    @Test
    void nonAdminLosesClientPriceAndProfitOnDetail() {
        TaskResponse masked = TaskFieldMasker.mask(detail(), false);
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
        TaskResponse masked = TaskFieldMasker.mask(detail(), true);
        assertEquals(new BigDecimal("120.00"), masked.getJobPriceUSD());
        assertEquals(new BigDecimal("1500000"), masked.getProfitVND());
    }

    @Test
    void maskingDoesNotTouchOtherFields() {
        // Chỉ 2 field của B5 bị che — mask nhầm sang field khác thì editor mất luôn thông tin
        // hợp lệ của chính mình (wageVND là tiền công của editor, không phải giá khách).
        TaskResponse masked = TaskFieldMasker.mask(detail(), false);
        assertEquals("t1", masked.getId());
        assertEquals(new BigDecimal("800000"), masked.getWageVND());
    }

    @Test
    void nullResponseStaysNull() {
        assertNull(TaskFieldMasker.mask((TaskResponse) null, false));
        assertNull(TaskFieldMasker.mask((TaskListItemResponse) null, true));
    }
}
