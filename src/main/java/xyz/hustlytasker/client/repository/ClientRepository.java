package xyz.hustlytasker.client.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.client.entity.Client;

import java.util.List;
import java.util.Optional;

// A5 stopgap — module chỉ đọc, không có method insert/update/delete nào ngoài những gì
// JpaRepository kế thừa sẵn (cố tình không dùng save()/delete() ở bất kỳ đâu trong task module).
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
}
