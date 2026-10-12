package xyz.hustlytasker.client.service;

import xyz.hustlytasker.client.entity.Client;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * F15 D1 (2026-09-01) — cổng ghi INSERT đầu tiên vào bảng {@code Client} (khác {@link ClientBillingService},
 * vốn chỉ UPDATE một cột sẵn có). {@code client} sở hữu bảng này; module {@code crm} (CrmActions) muốn tạo
 * một {@code Client} mới PHẢI gọi qua đây, không được mở {@code client::repository} rồi tự
 * {@code save()} — đúng nguyên tắc A1 (F05), cùng khuôn {@code ClientBillingService} (F14 D2).
 *
 * <p><b>Đây là cổng ghi thuần, KHÔNG PHẢI cổng validate</b> — cùng nguyên tắc javadoc
 * {@link ClientBillingService#deductForInvoice} đã nêu. Khoá advisory
 * ({@code pg_advisory_xact_lock}, msg#14), kiểm tra parent còn ACTIVE, và chống trùng tên cùng cấp
 * (msg#15, D5 của checklist F15) đều là việc của {@code CrmActions.createClient} (module {@code crm}) TRƯỚC
 * khi gọi method này — {@code crm} đã có sẵn quyền đọc {@code client::repository} để tự làm các kiểm tra
 * đó (D1). Method ở đây chỉ còn lại đúng một câu {@code INSERT}.
 *
 * <p>F15 Giai đoạn G (2026-09-02, checklist Giai đoạn F D8-D10) thêm ba method ghi nữa cho D3 backlog:
 * {@link #softDeleteSubtree}/{@link #restoreSubtree}/{@link #hardDeleteClient}. Cùng ranh giới như
 * {@code createClient} — {@code crm} tự đọc {@code client::repository} để walk cây/kiểm tra guard, method ở
 * đây chỉ còn lại câu ghi. {@code updateClient}/{@code mergeClientIntoParent}/{@code unmergeClient} vẫn CHƯA
 * có chữ ký (cố ý bỏ qua lượt này, checklist Giai đoạn F).
 */
public interface ClientAdminService {

    /**
     * msg#18-19 — tạo một {@code Client} mới, status {@code ACTIVE} mặc định, {@code depositBalance}
     * dùng default {@code ZERO} sẵn có của entity. {@code profileId} là khoá scope thật được lưu (đúng
     * schema facts F15 §0: {@code Client} ở lại Profile-scoped) — {@code workspaceId} KHÔNG phải tham số
     * ở đây vì cột đó cố ý không map (§0); {@code crm} tự resolve {@code workspaceId -> profileId} trước
     * khi gọi, cùng khuôn {@code FinanceProfileResolver} của F14.
     */
    Client createClient(String name, Integer parentId, String profileId);

    /**
     * D8 — {@code deleteClient}: soft-delete MỘT LƯỢT cho toàn bộ {@code clientIds} (đã được {@code crm}
     * walk xong cả subtree, gồm cả id gốc) — một câu UPDATE bulk, không phải N câu save() riêng lẻ.
     * {@code status} → {@code "SOFT_DELETED"}, {@code deletedAt}/{@code hardDeleteAfter}/{@code updatedAt}
     * set đúng như tham số truyền vào (caller tính {@code now}/{@code now + window} một lần, dùng chung cho
     * cả batch — mọi hàng trong cùng một lượt xoá phải cùng một mốc thời gian).
     */
    void softDeleteSubtree(List<Integer> clientIds, LocalDateTime deletedAt, LocalDateTime hardDeleteAfter);

    /**
     * P6 Giai đoạn B (2026-09-04) — {@code restoreClient}: nghịch đảo của {@link #softDeleteSubtree}.
     * {@code status} → {@code "ACTIVE"}, {@code deletedAt}/{@code hardDeleteAfter} → {@code null},
     * {@code updatedAt} → now, cho TOÀN BỘ {@code clientIds} (đã được {@code crm} walk xong cả subtree,
     * gồm cả id gốc).
     *
     * <h2>⚠️ Đây là thay đổi HÀNH VI, không phải refactor</h2>
     * Bản trước là {@code restoreClient(Integer)} — <b>một hàng duy nhất, cố ý không cascade</b> (F15 D9).
     * Quyết định đó dựa trên diagram F15, thứ <b>không vẽ chữ "cascade" cho restore</b>. Diagram
     * <b>P6 · Trash &amp; restore</b> thì vẽ: sequence msg#5 {@code collectClientSubtreeIds(id,
     * SOFT_DELETED)} rồi msg#8 {@code updateMany status=ACTIVE, deletedAt=null, hardDeleteAfter=null}.
     * Hai diagram chứa cùng một nửa đặc tả và mâu thuẫn nhau (finding {@code P6-4}, cùng hình dạng
     * {@code P7-7}); chủ dự án chốt 2026-09-04 ({@code Q-P6-2}) đi theo P6.
     *
     * <p><b>Chữ ký cũ bị THAY, không phải bị bổ sung.</b> Để lại {@code restoreClient(Integer)} bên cạnh
     * sẽ tạo một cửa thứ hai khôi phục được một hàng mà không đi qua guard trùng tên toàn subtree của
     * {@code crm} — đúng lớp lỗi "một rule enforced trên một path, để hở path kia" mà vòng review
     * F02+F03 đã trả giá 6/12 finding.
     *
     * <p>Không guard nào ở đây (cùng ranh giới "cổng ghi thuần" như ba method còn lại): thu thập subtree,
     * khoá advisory, kiểm parent còn sống và kiểm trùng tên đều là việc của {@code crm} TRƯỚC khi gọi.
     */
    void restoreSubtree(List<Integer> clientIds);

    /**
     * D10 — {@code permanentlyDeleteClient}: {@code DELETE} thật. Guard "còn con ACTIVE" (D6) là việc của
     * {@code crm} TRƯỚC khi gọi (đã có {@code client::repository} đọc). Guard "còn Invoice" KHÔNG pre-check
     * ở đây — để {@code Invoice_clientId_fkey ON DELETE RESTRICT} tự chặn ở DB, caller ({@code crm}) bắt
     * {@code DataIntegrityViolationException} và dịch sang lỗi thân thiện (D10 — tránh mở một cạnh module
     * mới `crm -> finance` chỉ để pre-check sự tồn tại của Invoice).
     */
    void hardDeleteClient(Integer clientId);

    /**
     * Drag-and-drop "move to a new client" — reparents one client, {@code updatedAt} stamped as
     * {@code LocalDateTime.now()} (pure stamp, no decision reads it — same boundary as
     * {@link #restoreSubtree}, unlike {@link #softDeleteSubtree}'s caller-supplied timestamps). Cùng ranh
     * giới "cổng ghi thuần" như bốn method còn lại: khoá advisory, kiểm client/parent đích còn ACTIVE, kiểm
     * bất biến cây-1-cấp, và chống trùng tên ở đích đều là việc của {@code crm.ClientService} TRƯỚC khi gọi.
     */
    void moveClient(Integer clientId, Integer newParentId);

    /**
     * Drag-and-drop reorder — ghi lại {@code sortOrder} mới cho một lô client cùng lúc (khoá tương ứng
     * trong map), cùng một {@code updatedAt = now()} cho cả lô. {@code crm.ClientService} đã kiểm
     * {@code sortOrderByClientId.keySet()} khớp đúng tập client gốc ACTIVE của caller trước khi gọi —
     * method này chỉ còn lại câu ghi.
     */
    void updateSortOrders(Map<Integer, Integer> sortOrderByClientId);

    /**
     * Client rename — ghi {@code name} mới cho một client, {@code updatedAt} stamped as
     * {@code LocalDateTime.now()} (pure stamp, same boundary as {@link #moveClient}). Cùng ranh giới
     * "cổng ghi thuần" như năm method còn lại: khoá advisory và chống trùng tên cùng cấp đều là việc
     * của {@code crm.ClientService} TRƯỚC khi gọi.
     */
    void renameClient(Integer clientId, String newName);

    /**
     * Portal requests switch — writes {@code acceptsRequests} for one client, {@code updatedAt} stamped as
     * {@code LocalDateTime.now()}. Same "pure write gate" boundary as {@link #renameClient}: access and
     * ACTIVE checks are {@code crm.ClientService}'s job before calling.
     */
    void setAcceptsRequests(Integer clientId, boolean acceptsRequests);

    /** Sidebar folder — writes {@code brandFolderId} ({@code null} puts the brand at the top level). */
    /** VX-R08 — this brand's "links need a password" rule. Nothing else on the client is touched. */
    void setRequireLinkPassword(Integer clientId, boolean required);

    void setBrandFolder(Integer clientId, String brandFolderId);

    /** VX-E01 — the brand's kind. Same pure-write boundary: root-only and link checks are crm's job. */
    void setBrandKind(Integer clientId, xyz.hustlytasker.client.entity.BrandKind kind);

    /** VX-NAV-TIMELINE — the project's period; both null clears it back to automatic. Same pure-write boundary. */
    void setTimeline(Integer clientId, java.time.LocalDate startDate, java.time.LocalDate endDate);

    /** V60 — the project's stage on the Project Level View; {@code null} clears it. Same pure-write boundary. */
    void setProjectStage(Integer clientId, String stage);

    /** VX-E01 — the brand's image URL ({@code null} clears it). Same pure-write boundary. */
    void setLogoUrl(Integer clientId, String logoUrl);

    /** VX-E03 — marks the example brand (root only). Same pure-write boundary. */
    void markSample(Integer clientId);

    /** Project brief — {@code null} clears it; stamps {@code briefUpdatedAt}/{@code briefUpdatedById}. Same pure-write boundary. */
    void setBrief(Integer clientId, String brief, String updatedById);
}
