package xyz.hustlytasker.client.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

// A5 stopgap (F04): Client thật có 16 cột (V1__baseline.sql:520), thuộc CRM/Client-portal (F09/F10/F15).
// F04 chỉ map 3 cột tối thiểu để validate Task.clientId (message #6).
//
// F09 Giai đoạn B (2026-08-27) mở rộng thêm 5 cột mà cổng client portal cần — đúng như comment gốc ở đây
// dự đoán ("Mở rộng dần khi F09/F10/F15 build"). Module này VẪN CHỈ ĐỌC: không có code path nào
// ghi/tạo/xoá Client, kể cả trong `portal`. Quyết định A12 đã cố ý gạt `createSubClientViaToken` (đường
// cho khách ẩn danh tạo Client mới) ra khỏi bản đầu, nên không có lý do nào để thêm đường ghi ở đây.
//
// `Client` KHÔNG chuyển sang module `portal`: `task` đã phụ thuộc `client::repository`, nên để `client`
// phụ thuộc ngược lên trên sẽ đóng vòng module (quyết định A9). Nó ở lại đây làm module entity dùng chung.
@Entity
@Table(name = "\"Client\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Client {

    // DB dùng serial int (Client_id_seq), KHÔNG phải text/UUID như mọi entity khác trong dự án.
    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private Integer id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    // ---- F09 Giai đoạn B: cổng portal cần đọc trạng thái sống/chết của khách ----

    /**
     * {@code text DEFAULT 'ACTIVE'}, KHÔNG phải enum — nên không có gì ở tầng DB chặn một giá trị lạ.
     * Quyết định A11: khách không ACTIVE ⇒ mọi {@code ClientShareLink} của họ chết ngay, trả về đúng
     * {@code PORTAL_LINK_UNAVAILABLE} như token bịa.
     */
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status;

    /** Soft-delete. A11: khác null ⇒ link portal chết ngay, không đợi tới hardDeleteAfter. */
    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;

    /**
     * Cửa sổ khôi phục. Lưu ý {@code Invoice_clientId_fkey} là {@code ON DELETE RESTRICT}: khách đã có
     * hoá đơn thì KHÔNG BAO GIỜ hard-delete được, nên với nhóm đó cột này thực tế không bao giờ tới hạn —
     * chính là lý do A11 không chọn phương án "để link sống tới lúc hard-delete".
     */
    @Column(name = "\"hardDeleteAfter\"")
    private LocalDateTime hardDeleteAfter;

    /** Sub-client ("brand" trong ngôn ngữ của portal — xem §3 cụm 4, msg#39). Null = client gốc. */
    @Column(name = "\"parentId\"")
    private Integer parentId;

    /** Khách đã bị gộp vào một client khác. */
    @Column(name = "\"mergedIntoId\"")
    private Integer mergedIntoId;

    /**
     * F14 D2 (2026-08-30) — cột GHI đầu tiên của cả module {@code client}. {@code numeric(65,30) DEFAULT 0
     * NOT NULL}. KHÔNG được set trực tiếp qua {@code clientRepository.save()} ở bất kỳ module ngoài nào —
     * đường ghi DUY NHẤT là {@link xyz.hustlytasker.client.service.ClientBillingService}
     * ({@code deductForInvoice}/{@code refund}), cả hai đều là một câu {@code UPDATE ... LEAST(...)} nguyên
     * tử ở {@code ClientRepository}, không phải read-then-write qua entity này — xem javadoc service đó vì
     * sao (race giữa hai invoice đồng thời cho cùng một khách).
     */
    @Builder.Default
    @Column(name = "\"depositBalance\"", nullable = false, precision = 65, scale = 30)
    private java.math.BigDecimal depositBalance = java.math.BigDecimal.ZERO;

    // CỐ Ý CHƯA MAP: tier (enum native `ClientTier`, có giá trị viết thường 'standard' lẫn với 4 giá trị
    // viết hoa — map thành Java enum sẽ cần một hằng số tên `standard`, và chưa feature nào cần đọc nó),
    // aiScore, frictionIndex, inputQuality, paymentRating, workspaceId, createdAt, updatedAt. Hibernate
    // `validate` chỉ đòi cột ĐÃ map phải tồn tại, không đòi ngược lại — bỏ trống là an toàn. Ghi ra để lần
    // sau không ai tưởng là sót.
}
