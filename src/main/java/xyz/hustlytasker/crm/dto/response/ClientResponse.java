package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

/**
 * F15 msg#6-8 {@code getClients}, và trả về của {@code createClient} (msg#18-19). Chỉ 8 trường —
 * {@code deletedAt}/{@code hardDeleteAfter}/{@code mergedIntoId} cố ý vắng mặt ở DTO này: chúng chỉ có ý
 * nghĩa cho {@code getTrashedClients} (D3, chưa build), một khách hàng ACTIVE bình thường không cần hiện.
 *
 * <p><b>Giai đoạn C — {@link #subsidiaries} thêm cho {@code getClients}</b>: msg#6-8 vẽ
 * {@code client.findMany(parentId null, ..., include subsidiaries)}, tức mỗi client gốc mang kèm DANH SÁCH
 * con của nó (không phải một mảng phẳng rời rạc mà FE tự nối lại) — cùng hình dạng Prisma {@code include}
 * gốc. Chỉ MỘT cấp sâu, cùng giới hạn {@code ClientRepository.findPortalScope} đã lập cho cả dự án (không
 * có bằng chứng nào về cây sâu hơn). {@code null} cho mọi client KHÔNG phải kết quả của {@code getClients}
 * (vd trả về của {@code createClient}, hoặc chính một client con) — phân biệt "chưa nạp" với "không có con
 * nào" (rỗng) không quan trọng ở DTO tầng ngoài cùng này. {@code Project}/{@code Task} CỐ Ý KHÔNG nested ở
 * đây dù §3 cụm A gọi chung là "cây client+project+task": không message nào tả chính xác trường nào của
 * hai bảng đó cần hiện trên MÀN HÌNH DANH SÁCH — đưa cả cây vào một DTO phẳng ở đây là đoán hình dạng
 * (§1.1 cấm). Đọc tự nhiên hơn: {@code getClientDetail} (D3, chưa build) là nơi drill-in xem Project/Task
 * của MỘT client, {@code getClients} chỉ là danh sách tổng quan.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientResponse {

    private Integer id;
    private String name;
    private Integer parentId;
    private String status;
    private String tier;
    private Integer inputQuality;
    private Integer paymentRating;
    private BigDecimal depositBalance;
    /** Folder list only, and only when VIEW_MONEY covers this brand. */
    private BigDecimal revenueUSD;
    private BigDecimal openRevenueUSD;
    private Boolean acceptsRequests;

    /** VX-R08 — this brand's client links must carry a password before they open. */
    private Boolean requireLinkPassword;
    /** Sidebar group ({@code RETAINER}/{@code ONE_OFF}), {@code null} = none. Only ever set on root clients. */
    /** V57 — the sidebar folder this brand is filed under; null = the tree's top level. Root clients only. */
    private String brandFolderId;

    /** VX-NAV-TIMELINE — the project's own period; both null = automatic (its tasks' deadlines describe it). */
    private java.time.LocalDate startDate;

    private java.time.LocalDate endDate;
    /** V60 — the project's stage set by hand on the Project Level View; null = read from its tasks. */
    private String projectStage;
    /** VX-E01 — CLIENT or INTERNAL; meaningful on a root (a campaign follows its brand). */
    private String brandKind;
    /** VX-E01 — the brand's image; null = initials. */
    private String logoUrl;
    /** VX-E03 — the ready-made example brand (root only). */
    private Boolean sample;
    private List<ClientResponse> subsidiaries;
}
