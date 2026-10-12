package xyz.hustlytasker.portal.audit;

/**
 * D3 (F13 checklist, 2026-08-30) — cổng ghi DUY NHẤT vào {@code AuditLog}. {@code portal} sở hữu bảng
 * này (xem javadoc {@link xyz.hustlytasker.portal.entity.AuditLog}); mọi module khác muốn ghi audit
 * PHẢI gọi qua đây, không được mở {@code portal::entity}/{@code portal::repository} rồi tự
 * {@code save()} — đúng nguyên tắc A1 của F05 ("chỉ module sở hữu mới ghi bảng của nó"), cùng khuôn
 * {@code ClientRequestActionsServiceImpl.accept} gọi {@code TaskService.createTask} thay vì tự viết
 * {@code Task} (F10 A1).
 *
 * <p>{@code payroll} là caller ĐẦU TIÊN — 4 hành động:
 * {@code payroll.bonus_calculated}, {@code payroll.bonus_reverted}, {@code payroll.payment_confirmed},
 * {@code payroll.payment_reverted} (hai cái sau đổi tên khỏi {@code payroll.locked}/
 * {@code payroll.unlocked} mà diagram vẽ — D3's sub-finding: neither touches {@code PayrollLock}).
 *
 * <h2>P7 F1 — LUẬT: bọc {@code try/catch} hay để ném?</h2>
 *
 * <p>Chủ dự án chốt 2026-09-03: <i>hành động không hoàn tác được thì audit bắt buộc (để ném, nghiệp vụ
 * rollback theo); hành động hoàn tác được thì bọc best-effort</i>. Nhưng "hoàn tác được" đọc trần là mơ
 * hồ, và trước lượt này ranh giới **chưa được viết ở đâu cả** — nó chỉ tồn tại dưới dạng quyết định rời
 * tại từng call site, nên mỗi action thêm sau đều phải đoán lại. Đây là ranh giới đó, viết thành hai
 * điều kiện kiểm được:
 *
 * <p><b>Để lời gọi {@code record()} TRẦN (không {@code try/catch}) khi và chỉ khi CẢ HAI đúng:</b>
 *
 * <ol>
 *   <li><b>(a) Hành động không để lại vết nào khác trong dữ liệu.</b> Không phải "có nút undo không" —
 *       mà "nếu dòng audit mất, còn cách nào biết chuyện này đã xảy ra không?". Xoá cứng một hàng ⇒
 *       không. Soft-delete, đổi status, set một cột dấu thời gian ⇒ CÓ: hàng vẫn nằm đó và tự kể.
 *       <br>Đây là vế phân biệt {@code crm.share_link_revoked} (hàng còn nguyên, {@code revokedAt}
 *       chính là vết ⇒ BỌC) với {@code payroll.payment_reverted} (hàng {@code Payroll} bị xoá cứng,
 *       vắng mặt = {@code UNPAID}, không ai phân biệt được "chưa từng trả" với "đã trả rồi huỷ" ⇒ TRẦN).</li>
 *   <li><b>(b) Call site nằm TRONG transaction của nghiệp vụ</b> (caller có {@code @Transactional}).
 *       Nếu không, việc ném <b>không rollback được gì cả</b> — lệnh xoá đã commit xong từ trước — nó chỉ
 *       biến một thao tác đã thành công thành lỗi 500 về phía người dùng, tức làm hỏng thêm chứ không
 *       cứu được gì. Cùng hình dạng {@code P7-15}: một lớp bảo vệ trông thì có mà không hoạt động, chỉ
 *       lần này lệch theo chiều ngược lại.</li>
 * </ol>
 *
 * <p><b>Mặc định là BỌC.</b> Vế (a) sai ⇒ bọc. Vế (b) sai ⇒ bọc. Chỉ giao điểm mới để trần.
 *
 * <p><b>Bảng phân loại 16 điểm ghi hiện có (soát 2026-09-03):</b>
 *
 * <table border="1">
 *   <caption>Vết còn lại × transaction ⇒ cách xử lý</caption>
 *   <tr><th>Action</th><th>(a) mất vết?</th><th>(b) trong tx?</th><th>Cách</th></tr>
 *   <tr><td>{@code crm.client_permanently_deleted}</td><td>✔</td><td>✔</td><td><b>TRẦN</b></td></tr>
 *   <tr><td>{@code payroll.payment_reverted}</td><td>✔</td><td>✔</td><td><b>TRẦN</b></td></tr>
 *   <tr><td>{@code payroll.bonus_reverted}</td><td>✔</td><td>✔</td><td><b>TRẦN</b></td></tr>
 *   <tr><td>{@code finance.payment_deleted}</td><td>✔</td><td>✔ (OC D4)</td><td><b>TRẦN</b> — từ 2026-09-22</td></tr>
 *   <tr><td>{@code finance.billing_profile_deleted}</td><td>✔</td><td>✔ (OC D4)</td><td><b>TRẦN</b> — từ 2026-09-22</td></tr>
 *   <tr><td>{@code workspace.hard_deleted} (cron)</td><td>✔</td><td>✔ (OC E1c)</td><td><b>TRẦN</b> — từ 2026-09-23</td></tr>
 *   <tr><td>{@code crm.share_link_revoked}</td><td>✘ ({@code revokedAt})</td><td>✔</td><td>bọc — (a)</td></tr>
 *   <tr><td>8 điểm ghi còn lại (create/update/soft-delete/restore/config)</td><td>✘ (hàng còn)</td><td>—</td><td>bọc — (a)</td></tr>
 *   <tr><td>{@code AuditPortAdapter} (điểm thứ 16 — OC D11 gộp 5 adapter port cũ)</td><td colspan="2">không quyết định</td><td>caller quyết</td></tr>
 * </table>
 *
 * <p><b>Đếm theo ĐIỂM GHI, không theo action</b> — 16 lời gọi {@code record()} trong {@code src/main},
 * nhưng nhiều hơn 16 action: {@code BillingProfileServiceImpl} dùng một helper chung cho
 * {@code created}/{@code updated}/{@code deleted}, và {@code setClientShareLinkPassphrase} chọn giữa
 * {@code passphrase_set}/{@code passphrase_cleared} bằng một biểu thức điều kiện. ⚠️ Helper của
 * {@code BillingProfile} vì thế là chỗ DUY NHẤT mà một điểm ghi phục vụ ba action có câu trả lời (a)
 * khác nhau — javadoc tại chỗ nói rõ, đừng rút gọn nó thành "cả ba đều best-effort".
 *
 * <p>⚠️ Dòng "bọc — (b)" là chỗ luật này KHÔNG bảo vệ được gì: hành động mất vết thật, nhưng ném
 * cũng vô ích. Muốn chúng an toàn thì phải kéo call site vào trong một {@code @Transactional} trước.
 * <b>OC D4 (2026-09-22, OPEN_ITEMS N19, Q-OC-15 = b)</b> đã làm việc đó cho hai dòng {@code finance} (không có vết dự
 * phòng nào): {@code deletePayment}/{@code deleteBillingProfile} nay {@code @Transactional}, xoá + {@code flush()} rồi
 * {@code record()} TRẦN — audit hỏng ⇒ rollback ⇒ hàng còn (chứng minh ở {@code FinanceHardDeleteAuditIntegrationTest}).
 * <b>OC E1c (2026-09-23)</b> làm nốt {@code workspace.hard_deleted} (cron): {@code WorkspaceHardDeleteWorker} xoá + {@code flush()}
 * + {@code record()} TRẦN trong một transaction REQUIRES_NEW mỗi workspace; event dọn dẹp của ba listener cố ý vẫn ngoài
 * transaction (task có {@code Rating} không được chặn cả workspace). Dòng này ghi {@code workspaceId = null} — ghi id thật trong
 * transaction đang xoá hàng đó là treo (javadoc worker). Bảng không còn dòng "bọc — (b)" nào.
 *
 * <p>⚠️ Vế (b) chỉ có nghĩa vì {@code record()} là {@code REQUIRES_NEW} — xem
 * {@link AuditLogServiceImpl#record}. Gỡ annotation đó ra thì cả hai vế của luật này cùng sụp.
 */
public interface AuditLogService {

    /**
     * <p><b>P7 D12 (2026-09-03) — chữ ký lên 6 tham số, thêm {@code profileId}.</b> Không thêm overload:
     * một overload sẽ để 15 điểm ghi hiện có âm thầm chọn nhánh cũ và cột mới lại rỗng, tức đúng khoảng
     * trống mà {@code V14} vừa đi vá. Bắt mọi caller khai báo tenant của mình là có chủ đích.
     *
     * @param workspaceId nullable — một số hành động audit không gắn với đúng 1 workspace, cùng cột
     *                     {@code AuditLog.workspaceId} vốn cũng nullable.
     * @param profileId   nullable — trục tenant thứ hai ({@code V14__auditlog_profileid.sql}). Với hành
     *                    động cấp profile ({@code BillingProfile}, {@code BonusConfig},
     *                    {@code ClientShareLink}) đây là thứ DUY NHẤT nói dòng audit thuộc về ai, vì
     *                    {@code workspaceId} của chúng là {@code null}. Caller chỉ cầm {@code workspaceId}
     *                    thì resolve qua {@code Workspace.profileId} — cột đó cũng nullable, và
     *                    <b>nhánh null phải truyền {@code null} rồi đi tiếp, KHÔNG ném lỗi</b>: một dòng
     *                    audit thiếu ngữ cảnh vẫn tốt hơn một hành động nghiệp vụ bị rollback (P7-8).
     * @param actorUserId người thực hiện hành động (admin bấm nút), map vào {@code AuditLog.actorUserId}.
     * @param action      chuỗi tự do dạng {@code "module.event"}, ví dụ {@code "payroll.bonus_calculated"}.
     * @param targetType  loại đối tượng bị tác động — khác nhau theo hành động (vd {@code "PayrollLock"}
     *                    cho bonus_calculated, {@code "Payroll"} cho payment_confirmed).
     * @param targetId    id của đối tượng bị tác động, nullable nếu hành động không gắn 1 đối tượng đơn.
     */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId);

    /**
     * Status automation v2 (spec 7.1) — the same row with what changed in {@code beforeData}/{@code afterData} (either
     * may be null). Not the overload P7 D12 warns about: it still makes the caller name {@code profileId}. The
     * impersonator / MCP markers are merged into {@code afterData} exactly as for the six-argument form.
     */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId,
                java.util.Map<String, Object> beforeData, java.util.Map<String, Object> afterData);
}
