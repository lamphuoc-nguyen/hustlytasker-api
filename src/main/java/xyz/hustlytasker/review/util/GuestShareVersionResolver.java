package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;

import java.util.Objects;

/**
 * F08 C2 — {@code assertVersionInShare} (msg#40-41), dùng chung cho CẢ hai đường ghi của khách
 * (comment ở C1, quyết định ở C3). Một chỗ, không chép hai lần: đây chính là loại luật mà
 * {@code HISTORY_CODE_REVIEWS.md} §2.5 đếm được sáu lần bị "siết ở một đường, mở ở đường kia".
 *
 * <p><b>Đứng riêng, KHÔNG nhét vào {@link ReviewAccessGuard}</b>: guard đó nói về quyền của một
 * <i>người dùng đã đăng nhập</i> trên một workspace ({@code WorkspaceAccessService}, vai trò,
 * workspace ACTIVE). Ở đây không có người dùng nào cả — thẩm quyền duy nhất của khách là "đang cầm
 * một link còn sống", và phạm vi duy nhất là "những gì link đó bày ra". Trộn hai mô hình quyền vào
 * một class là cách nhanh nhất để một hôm nào đó gọi nhầm method của mô hình kia.
 *
 * <p><b>Mọi thất bại trả CÙNG một mã {@code GUEST_VERSION_NOT_IN_SHARE} (404)</b> — version không
 * tồn tại, version đã xoá mềm, asset không nằm trong board, hay bản cũ trên một link
 * {@code showAllVersions=false}: khách không được phép phân biệt bốn trường hợp đó. Cùng luật msg#5
 * đã áp cho cổng ({@code SHARE_UNAVAILABLE}), áp tiếp cho nội dung bên trong cổng.
 */
@Component
@RequiredArgsConstructor
public class GuestShareVersionResolver {

    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;

    /**
     * @param isHead bản này có đang là {@code currentVersionId} của asset không — điều kiện của
     *               {@code opt [isHead]} (msg#44) quyết định quyết định của khách có lan sang
     *               {@code ReviewAsset.statusId} và sang Task hay không. Tính MỘT LẦN ở đây rồi
     *               chuyền đi, để hai đường ghi không tự suy lại theo hai cách khác nhau.
     */
    public record ResolvedVersion(ReviewVersion version, ReviewAsset asset, boolean isHead) {
    }

    public ResolvedVersion resolve(ShareLink share, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE));

        // workspaceId phải khớp trước cả khi tra ShareLinkItem: rẻ hơn, và chặn thẳng một versionId
        // của workspace khác kể cả trong trường hợp (không nên xảy ra) board có dòng trỏ lạc.
        if (!Objects.equals(version.getWorkspaceId(), share.getWorkspaceId())) {
            throw new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE);
        }

        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(version.getAssetId())
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE));

        if (!shareLinkItemRepository.existsByShareLinkIdAndAssetId(share.getId(), asset.getId())) {
            throw new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE);
        }

        boolean isHead = Objects.equals(asset.getCurrentVersionId(), version.getId());

        // showAllVersions=false (MẶC ĐỊNH của ShareLink) ⇒ trang /r/ chỉ bày đúng bản mới nhất, nên
        // một request nhắm vào bản cũ là request khách KHÔNG thể phát ra từ giao diện. Chặn ở đây,
        // không ở service: nếu chỉ chặn ở đường quyết định thì đường comment vẫn cho khách bình luận
        // lên một bản họ không nhìn thấy. Bản thân luật "bản cũ chỉ lật state của chính nó" (§4 luật
        // 2) chỉ có nghĩa khi link BẬT showAllVersions.
        if (!isHead && !share.isShowAllVersions()) {
            throw new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE);
        }

        return new ResolvedVersion(version, asset, isHead);
    }
}
