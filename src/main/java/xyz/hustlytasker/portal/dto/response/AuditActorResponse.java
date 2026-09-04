package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.repository.AuditLogRepository;

/**
 * P7 — người thực hiện một hành động audit, đúng BA trường mà class diagram vẽ cho {@code User}
 * ({@code id}, {@code username}, {@code nickname}).
 *
 * <p><b>Không thêm trường "cho tiện".</b> Bảng {@code User} mang cả {@code email},
 * {@code phoneNumber}, {@code paymentAccountNum}, {@code paymentBankName} — một danh sách actor để lọc
 * không cần thứ nào trong số đó, và mỗi trường thừa là một trường rò ra ngoài qua một endpoint mà lý do
 * tồn tại là đọc nhật ký, không phải tra cứu nhân sự.
 */
@Builder
public record AuditActorResponse(String id, String username, String nickname) {

    public static AuditActorResponse from(AuditLogRepository.ActorProjection p) {
        return new AuditActorResponse(p.getId(), p.getUsername(), p.getNickname());
    }
}
