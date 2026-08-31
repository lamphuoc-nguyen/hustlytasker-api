package xyz.hustlytasker.finance.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * F09 · một dòng trong {@link Invoice}, dời sang {@code finance} cùng lượt với {@code Invoice} (F14 D1).
 * Đối chiếu {@code V1__baseline.sql:856}.
 *
 * <p>Bảng duy nhất trong nhóm này <b>không có cột thời gian nào</b> — không {@code createdAt}, không
 * {@code updatedAt}. Vòng đời của nó gắn chặt vào hoá đơn cha ({@code ON DELETE CASCADE}) — F14's
 * {@code voidInvoice} chỉ flip {@code status}, không xoá {@code Invoice} nên FK CASCADE này không thực sự
 * chạy trong luồng F14.
 *
 * <p>{@code taskId} nullable ({@code ON DELETE SET NULL}): một dòng hoá đơn có thể mô tả công việc không
 * ứng với Task nào, và xoá Task không được phép làm hỏng hoá đơn đã phát hành.
 */
@Entity
@Table(name = "\"InvoiceItem\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvoiceItem {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"invoiceId\"", nullable = false, columnDefinition = "text")
    private String invoiceId;

    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    @Column(name = "description", nullable = false, columnDefinition = "text")
    private String description;

    @Builder.Default
    @Column(name = "quantity", nullable = false)
    private Integer quantity = 1;

    @Column(name = "\"unitPrice\"", nullable = false)
    private BigDecimal unitPrice;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;
}
