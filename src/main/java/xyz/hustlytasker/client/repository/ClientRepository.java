package xyz.hustlytasker.client.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

// A5 stopgap — module chỉ đọc KHÔNG còn đúng tuyệt đối từ F14 D2: ba method cuối file là đường ghi DUY
// NHẤT vào depositBalance, gọi qua client.service.ClientBillingService (NamedInterface mới), không phải
// từ bất kỳ module ngoài nào gọi thẳng repository này.
@Repository
public interface ClientRepository extends JpaRepository<Client, Integer> {

    // B1 (message #6): validate clientId thuộc đúng profile trước khi gán vào Task.
    Optional<Client> findByIdAndProfileId(Integer id, String profileId);

    /**
     * F09 B5 (msg#6) — tập client mà một {@code ClientShareLink} với tới được: chính nó cộng các
     * <b>brand con</b> của nó.
     *
     * <p><b>Vì sao tập này nhiều hơn một client</b> — bằng chứng nằm trong chính diagram, không phải suy
     * đoán: {@code ShareLinkScope} mang {@code clientIds} số nhiều (msg#7), và msg#39 trả lỗi
     * <i>"Invalid brand"</i> khi wizard gửi lên một {@code clientId} ngoài phạm vi. Một wizard chỉ báo
     * "brand không hợp lệ" khi khách có nhiều brand để chọn; nếu phạm vi là đúng một client thì không có
     * gì để chọn và cũng không có lỗi đó. "Brand" = sub-client = {@code Client.parentId}.
     *
     * <p><b>Chỉ MỘT cấp con.</b> Không có bằng chứng nào trong schema hay diagram về cây sâu hơn, và
     * đệ quy sẽ là mở rộng quyền truy cập dựa trên phỏng đoán — đúng thứ §1.1 cấm. §2 recon query 6 đếm
     * {@code parentId IS NOT NULL} để biết thực tế có bao nhiêu brand; nếu dữ liệu thật có cây nhiều
     * tầng thì mở rộng ở đây, có chủ đích.
     *
     * <p><b>Ba bộ lọc là hàng rào, không phải trang trí:</b> {@code profileId} chặn một brand ở profile
     * khác lọt vào phạm vi qua một {@code parentId} lạc; {@code status = 'ACTIVE'} và
     * {@code deletedAt IS NULL} áp A11 cho <b>từng</b> brand chứ không riêng client gốc — một brand bị
     * xoá phải biến mất khỏi portal ngay, giống như client gốc bị xoá thì cả link chết;
     * {@code mergedIntoId IS NULL} loại hàng đã gộp vào client khác, vốn không còn là thực thể sống.
     */
    @Query("SELECT c FROM Client c "
            + "WHERE c.profileId = :profileId "
            + "AND c.status = 'ACTIVE' AND c.deletedAt IS NULL AND c.mergedIntoId IS NULL "
            + "AND (c.id = :rootClientId OR c.parentId = :rootClientId)")
    List<Client> findPortalScope(@Param("rootClientId") Integer rootClientId,
                                 @Param("profileId") String profileId);

    // F09 B5 msg#47's shape, F14 msg#47 reuses it — client tồn tại + sống + đúng profile.
    Optional<Client> findByIdAndStatusAndProfileId(Integer id, String status, String profileId);

    // F15 Giai đoạn C — getClients (msg#6-8, "parentId null ... include subsidiaries") + createClient's
    // duplicate-name check (msg#15, D5). Hai method tách theo parentId null/không-null thay vì một method
    // nhận Integer nullable, vì Spring Data JPA dịch tham số null thành "= NULL" (không match được NULL
    // trong SQL) chứ không tự đổi sang "IS NULL" — cùng cái bẫy đã biết ở nhiều repository khác của dự án.
    List<Client> findByProfileIdAndParentIdIsNullAndStatus(String profileId, String status);

    List<Client> findByProfileIdAndParentIdAndStatus(String profileId, Integer parentId, String status);

    /**
     * Every live sub-client of a profile in ONE query, for getClients to group by parent itself.
     *
     * <p>Before this, getClients read the roots and then asked for each root's children separately: an agency
     * with 50 brands cost 51 queries for one list, and the dashboard asks for that list on every page. The
     * existing {@code Client_profileId_status_idx} covers this the same way it covered the per-parent reads,
     * so the saving costs no new index.
     */
    List<Client> findByProfileIdAndParentIdIsNotNullAndStatus(String profileId, String status);

    // F15 Giai đoạn G — permanentlyDeleteClient's D6 guard: chặn nếu còn con status khác MERGED (con ACTIVE
    // hoặc SOFT_DELETED đều tính, chỉ MERGED mới coi là "không còn sống độc lập").
    boolean existsByParentIdAndStatusNot(Integer parentId, String status);

    // F15 Giai đoạn G — getTrashedClients (D11): danh sách phẳng, không cây, status SOFT_DELETED, mới nhất
    // trước.
    List<Client> findByProfileIdAndStatusOrderByDeletedAtDesc(String profileId, String status);

    // ---- F14 D2 — CAS depositBalance. Ba method dưới CHỈ được gọi từ ClientBillingServiceImpl, không
    // export ra ngoài repository này cho service khác của module client (chưa có, nhưng để lại làm rào).

    /**
     * Khoá row TRƯỚC khi tính clamp (D2 note: "clamp phải atomic trong một statement... hoặc một
     * SELECT ... FOR UPDATE tương đương"). Native vì JPQL không diễn đạt được {@code FOR UPDATE} trên một
     * cột đơn lẻ gọn — cùng lý do {@code PayrollLockRepository.acquireAdvisoryLock} (F13) đi native.
     * Khoá tự nhả khi transaction hiện tại commit/rollback; caller PHẢI ở trong transaction
     * {@code Propagation.REQUIRED} (xem javadoc {@code ClientBillingService}) để một rollback ở msg#24
     * cũng nhả khoá và hoàn tác luôn phần tính clamp.
     */
    @Query(value = "SELECT \"depositBalance\" FROM \"Client\" WHERE id = :clientId FOR UPDATE", nativeQuery = true)
    BigDecimal lockDepositBalanceForUpdate(@Param("clientId") Integer clientId);

    // Giá trị TRỪ đã được service tính clamp SẴN (min(requested, balance đã khoá), floor 0, D5) — câu
    // này chỉ ghi, không tự clamp lần hai, để không có hai nơi diễn đạt cùng một công thức.
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Client c SET c.depositBalance = c.depositBalance - :amount WHERE c.id = :clientId")
    void decrementDepositBalance(@Param("clientId") Integer clientId, @Param("amount") BigDecimal amount);

    // voidInvoice — hoàn lại đúng số đã trừ (clientDepositDeducted, D5). Không cần khoá/clamp: cộng dồn
    // luôn an toàn với concurrent update trên cùng một câu UPDATE nguyên tử, không có giá trị nào bị mất.
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Client c SET c.depositBalance = c.depositBalance + :amount WHERE c.id = :clientId")
    void incrementDepositBalance(@Param("clientId") Integer clientId, @Param("amount") BigDecimal amount);

    /**
     * P4 {@code E1} ({@code analytics}) — tên khách hàng cho một nhúm id, dùng hiển thị trên màn "Hồ
     * sơ vi phạm". Projection chứ không {@code Client}: caller ở module khác chỉ cần đúng hai cột.
     *
     * <p><b>Không lọc tenant, và điều đó an toàn ở ĐÂY vì lý do cụ thể</b>: tập id truyền vào được
     * lấy ra từ {@code Task.clientId} của những task đã được lọc theo {@code workspaceId} của người
     * gọi, nên không có id nào lọt vào từ phía client. Một caller tương lai lấy id từ thân request
     * <b>không được</b> dùng method này — dùng {@link #findByIdAndProfileId}.
     */
    @xyz.hustlytasker.common.repository.CrossProfileQuery("OC D10 — tập id lấy từ Task.clientId của những task ĐÃ lọc theo "
            + "workspaceId của người gọi (analytics E1), nên trục tenant đã được kẹp một tầng trên; không có id nào từ thân request.")
    List<IdNameProjection> findByIdIn(java.util.Collection<Integer> ids);

    interface IdNameProjection {
        Integer getId();

        String getName();
    }
}
