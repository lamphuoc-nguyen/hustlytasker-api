package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.PayrollLock;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollLockStatusResponse {

    private Integer month;
    private Integer year;
    private boolean isLocked;
    private LocalDateTime lockedAt;
    private String lockedBy;

    public static PayrollLockStatusResponse fromEntity(PayrollLock lock) {
        return PayrollLockStatusResponse.builder()
                .month(lock.getMonth())
                .year(lock.getYear())
                .isLocked(Boolean.TRUE.equals(lock.getIsLocked()))
                .lockedAt(lock.getLockedAt())
                .lockedBy(lock.getLockedBy())
                .build();
    }

    // Chưa có dòng PayrollLock nào cho cycle này — "chưa khóa" theo state diagram §4, không phải lỗi.
    public static PayrollLockStatusResponse unlocked(Integer month, Integer year) {
        return PayrollLockStatusResponse.builder()
                .month(month)
                .year(year)
                .isLocked(false)
                .build();
    }
}
