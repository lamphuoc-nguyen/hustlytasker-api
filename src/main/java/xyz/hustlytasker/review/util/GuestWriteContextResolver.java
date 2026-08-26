package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.dto.request.GuestIdentityFields;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.service.GuestSessionService;

/**
 * F08 — hai bước mở đầu BẮT BUỘC của mọi endpoint GHI của khách, gói lại làm một để không có đường
 * nào làm sai thứ tự.
 *
 * <p><b>Thứ tự là vấn đề an ninh, không phải văn phong</b> (📌(b) của {@code CODE_REVIEW_FINDINGS}
 * §8.4): {@code requireShare} phải chạy TRƯỚC, và {@code share.getId()} lấy được từ nó mới là thứ
 * chuyền xuống {@code resolveGuestForWrite}. Làm ngược lại — tin thẳng token của khách rồi mới xét
 * link — thì một khách còn giữ token của link mà chủ workspace vừa đặt mật khẩu (hoặc vừa thu hồi,
 * hoặc vừa hết hạn) sẽ tiếp tục ghi như chưa có gì xảy ra: cổng chỉ chặn người CHƯA có token.
 * {@code createIdentity} của Giai đoạn B đã làm đúng thứ tự này; class này là chỗ để C/D/E không
 * phải nhớ lại nó lần nữa.
 *
 * <p>Không có {@code @Transactional} ở đây: {@code resolveGuestForWrite} tự mang transaction của
 * riêng nó (nó có thể INSERT một {@code GuestSession} mới), và bọc thêm một lớp nữa chỉ khiến mọi
 * request đọc-rồi-từ-chối mở một transaction ghi vô ích — đúng lý do F08-2 gỡ {@code @Transactional}
 * khỏi {@code resolveGate}.
 */
@Component
@RequiredArgsConstructor
public class GuestWriteContextResolver {

    private final GuestShareGateService guestShareGateService;
    private final GuestSessionService guestSessionService;

    public record GuestWriteContext(ShareLink share, GuestSession guest) {
    }

    /**
     * @param identity nhánh danh tính inline của §5.6(a) — body của cả comment lẫn decision đều được
     *                 phép tự mang tên+email thay cho một lần gọi {@code POST /identity} trước đó.
     *                 Có thể null cho endpoint nào không nhận nhánh này.
     */
    public GuestWriteContext resolve(String slug,
                                     String unlockToken,
                                     String guestToken,
                                     GuestIdentityFields identity,
                                     String userAgent) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        GuestSession guest = guestSessionService.resolveGuestForWrite(
                share.getId(),
                guestToken,
                identity == null ? null : identity.getGuestName(),
                identity == null ? null : identity.getGuestEmail(),
                userAgent);
        return new GuestWriteContext(share, guest);
    }
}
