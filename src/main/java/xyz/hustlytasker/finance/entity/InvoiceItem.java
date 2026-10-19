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

    /** Invoice editor (V99) — the line's position on the sheet, 0-based. Lines issued before V99 are all 0 (id order). */
    @Builder.Default
    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder = 0;

    /** Invoice editor (V99) — a per-line discount in percent; null = none. {@link #amount} is already net of it. */
    @Column(name = "\"discountPercent\"")
    private BigDecimal discountPercent;

    /**
     * Invoice editor (V99) — the heading of the group this line is printed under (a project, a brand, any text); null = no
     * group. Consecutive lines with the same label form one group on the sheet.
     */
    @Column(name = "\"groupLabel\"", columnDefinition = "text")
    private String groupLabel;
}
