package xyz.hustlytasker.client.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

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
//
// F15 Giai đoạn B (2026-09-01): thêm `tier`/`inputQuality`/`paymentRating` (12/17 cột) — xem bảng "schema
// facts" của F15_CRM_SHARELINK_CHECKLIST.md §0. `@GeneratedValue(IDENTITY)` mới thêm trên `id`: module này
// CHƯA TỪNG tạo dòng `Client` mới trước F15 (luôn đọc-only, xem lịch sử comment ở trên), nên trước đây
// không cần chiến lược sinh khoá — `ClientAdminService.createClient` (F15 D1) là lần ghi INSERT đầu tiên.
@Entity
@Table(name = "\"Client\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
// OC D10 (OPEN_ITEMS N16): bảng khoá theo profileId, không có workspaceId — khai ProfileScopedEntity để trục thứ hai của
// WorkspaceScopedRepositoryTest ép mọi query nhiều dòng của ClientRepository lọc profileId hoặc khai @CrossProfileQuery.
public class Client implements xyz.hustlytasker.common.entity.ProfileScopedEntity {

    // DB dùng serial int (Client_id_seq), KHÔNG phải text/UUID như mọi entity khác trong dự án.
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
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
     *
     * <p>N78 (đợt rà SQL 2026-10-29): {@code updatable = false} cưỡng chế luật trên. Không có nó, mọi
     * {@code save(Client)} để sửa field khác ghi lại cả số dư đọc từ lúc nạp, đè lên một lượt trừ/hoàn cọc đã commit
     * giữa chừng. Cột vẫn ghi được lúc INSERT; mọi thay đổi sau đó đi qua hai câu UPDATE của {@code ClientRepository}.
     */
    @Builder.Default
    @Column(name = "\"depositBalance\"", nullable = false, updatable = false, precision = 65, scale = 30)
    private java.math.BigDecimal depositBalance = java.math.BigDecimal.ZERO;

    /**
     * F15 Giai đoạn B — xem javadoc {@link ClientTier} vì sao đây là enum Java thật (checklist ban đầu
     * khuyến nghị {@code String}, thực chạy cho thấy {@code NAMED_ENUM} không hỗ trợ điều đó).
     *
     * <p>{@code @Builder.Default} bắt buộc phải khớp default DB ({@code standard}) — cột {@code NOT NULL},
     * và Hibernate ghi NULL tường minh cho field không set qua builder (khác hẳn việc BỎ QUA cột để DB tự
     * áp default). Không có default Java ở đây, {@code ClientAdminService.createClient} (F15 D1) sẽ vỡ
     * ràng buộc NOT NULL ngay lần INSERT đầu tiên.
     */
    @Builder.Default
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "tier", nullable = false)
    private ClientTier tier = ClientTier.standard;

    /**
     * F15 Giai đoạn B — {@code integer DEFAULT 3 NOT NULL}. {@code @Builder.Default} khớp default DB, cùng
     * lý do bắt buộc như {@link #tier} ở trên (cột NOT NULL, không set qua builder = Hibernate ghi NULL
     * tường minh, không phải "để DB tự lo").
     */
    @Builder.Default
    @Column(name = "\"inputQuality\"", nullable = false)
    private Integer inputQuality = 3;

    /** F15 Giai đoạn B — {@code integer DEFAULT 3 NOT NULL}, cùng lý do bắt buộc {@code @Builder.Default} như trên. */
    @Builder.Default
    @Column(name = "\"paymentRating\"", nullable = false)
    private Integer paymentRating = 3;

    /**
     * F15 Giai đoạn D (2026-09-01) — bản vá một bug thật của Giai đoạn B: cột này
     * {@code timestamp NOT NULL} nhưng KHÔNG có {@code DEFAULT} nào ở DB (khác {@code createdAt}, có
     * {@code DEFAULT CURRENT_TIMESTAMP}) — để nó ngoài entity như bản Giai đoạn B làm khiến
     * {@code ClientAdminService.createClient}'s INSERT vỡ {@code NOT NULL} constraint trên MỌI lần gọi
     * thật, một lỗi không lộ ra ở Giai đoạn B vì chưa có test nào chạy INSERT đó qua Postgres thật —
     * {@code CrmCreateClientNameRaceIntegrationTest} (Giai đoạn D) là lần đầu, và bắt được ngay.
     * {@code ClientAdminServiceImpl.createClient} PHẢI set field này tường minh ở mọi INSERT — không có
     * DB default nào đỡ hộ như {@link #tier}/{@link #inputQuality}/{@link #paymentRating}.
     */
    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    /**
     * F15 drag-and-drop (V16 migration) — display order among siblings (same {@code parentId}), lower
     * first. {@code integer DEFAULT 0 NOT NULL}. Only root clients (parentId null) expose a reorder
     * endpoint today ({@code ClientService#reorderClients}); the column is on every row (not just roots)
     * so a future sub-client reorder doesn't need its own migration.
     */
    @Builder.Default
    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder = 0;

    /**
     * V22 migration — whether the client can submit new task requests through their portal
     * ({@code ClientTaskRequestService#submit}). {@code boolean DEFAULT true NOT NULL}; {@code @Builder.Default}
     * matches the DB default for the same NOT NULL reason as {@link #tier}. Only write path is
     * {@code ClientAdminService#setAcceptsRequests}.
     */
    @Builder.Default
    @Column(name = "\"acceptsRequests\"", nullable = false)
    private Boolean acceptsRequests = true;

    /**
     * V57 — the sidebar folder this brand is filed under, or null for one at the tree's top level. Root clients
     * only: a campaign shows under its brand, never under a heading of its own.
     *
     * <p>Replaces the pre-V57 {@code clientGroup} enum, whose column is still in the database as the record of
     * what these rows were, and is deliberately not mapped here — one source of truth in the code.
     */
    @Column(name = "\"brandFolderId\"", columnDefinition = "text")
    private String brandFolderId;

    /**
     * V53 (VX-R08) — this brand's own rule: a client link that shows its work must carry a password. Request-time
     * only: a link with no password set doesn't open while this is on, and an existing one can't be cleared. Only
     * write path is {@code ClientAdminService#setRequireLinkPassword}.
     */
    @Builder.Default
    @Column(name = "\"requireLinkPassword\"", nullable = false)
    private Boolean requireLinkPassword = false;

    /** V43 (VX-E01) — a client's brand or the agency's own; read on the root. Written by ClientAdminService only. */
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "\"brandKind\"", nullable = false, columnDefinition = "text")
    private BrandKind brandKind = BrandKind.CLIENT;

    /** V43 — the brand's image (public URL from the image pipeline); null = initials. */
    @Column(name = "\"logoUrl\"", columnDefinition = "text")
    private String logoUrl;

    /** V44 (VX-E03) — the ready-made example brand; set on its root only. Written by ClientAdminService only. */
    @Builder.Default
    @Column(name = "\"isSample\"", nullable = false)
    private Boolean isSample = false;

    /**
     * V31 migration — the project brief (rich-text HTML), {@code null} = none. Deliberately NOT part of
     * {@code ClientResponse}: {@code getClients} returns every client, and briefs can be long — the project
     * page reads it through {@code ClientService#getBrief}. Only write path is {@code ClientAdminService#setBrief}.
     */
    /**
     * VX-NAV-TIMELINE (V56) — the project's own period. Both null = automatic: the project is described by its
     * tasks' deadlines instead, which is what {@code ProjectProgressResponse} reports.
     */
    @Column(name = "\"startDate\"")
    private java.time.LocalDate startDate;

    @Column(name = "\"endDate\"")
    private java.time.LocalDate endDate;

    /**
     * V60 — the project's stage on the Project Level View: IN_PROGRESS, IN_REVISIONS, CLIENT_APPROVAL, DONE or
     * ARCHIVED. {@code null} = not set by hand (the board reads it from the tasks). Write path is
     * {@code ClientAdminService#setProjectStage}.
     */
    @Column(name = "\"projectStage\"", columnDefinition = "text")
    private String projectStage;

    @Column(name = "brief", columnDefinition = "text")
    private String brief;

    @Column(name = "\"briefUpdatedAt\"")
    private LocalDateTime briefUpdatedAt;

    @Column(name = "\"briefUpdatedById\"", columnDefinition = "text")
    private String briefUpdatedById;

    // CỐ Ý CHƯA MAP: aiScore, frictionIndex, workspaceId, createdAt — không diagram nào của F15 đọc chúng
    // (checklist §0/§1 "Answerable"). `workspaceId` đặc biệt: `Client` ở lại Profile-scoped, không phải
    // Workspace-scoped (đúng `BillingProfile`/`PricingRule` của F14), nên cột này không có lý do để map dù
    // tồn tại thật trong baseline. `createdAt` an toàn để bỏ trống vì có `DEFAULT CURRENT_TIMESTAMP` —
    // khác hẳn `updatedAt` ở trên, đây là lý do duy nhất một cột "để trống được" còn cột kia thì không.
    // Hibernate `validate` chỉ đòi cột ĐÃ map phải tồn tại, không đòi ngược lại — bỏ trống là an toàn.
}
