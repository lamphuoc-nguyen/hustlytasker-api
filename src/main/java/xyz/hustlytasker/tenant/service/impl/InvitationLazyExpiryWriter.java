package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;

/**
 * F0 lazy-check (F03_MEMBERSHIP_INVITE_CHECKLIST.md): khi C1/C2 phát hiện 1 invitation PENDING đã hết
 * hạn, phải ghi status=EXPIRED xuống DB ngay cả khi request đó sau đó vẫn throw lỗi cho client (accept/
 * decline thất bại vì hết hạn). Bug thật bắt được lúc chạy test, không phải compile: nếu ghi trong CÙNG
 * transaction với acceptInvitation/declineInvitation (cả 2 đều @Transactional), Spring's default
 * rollback-on-RuntimeException rollback luôn write này khi method ném AppException(INVITATION_EXPIRED)
 * ngay sau đó — invitation kẹt lại PENDING trong DB dù response đã báo EXPIRED cho client.
 * PROPAGATION_REQUIRES_NEW qua 1 bean riêng (self-invocation trong cùng class không tạo transaction mới
 * vì bypass Spring AOP proxy) đảm bảo write này commit độc lập, sống sót qua rollback của caller.
 */
@Component
@RequiredArgsConstructor
class InvitationLazyExpiryWriter {

    private final WorkspaceInvitationRepository workspaceInvitationRepository;
    private final xyz.hustlytasker.tenant.repository.ProfileInvitationRepository profileInvitationRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markExpiredIfStillPending(String invitationId) {
        // respondedAt=null có chủ đích: đây là hệ thống tự phát hiện hết hạn, không phải user response.
        workspaceInvitationRepository.casUpdateStatus(invitationId, InvitationStatus.PENDING, InvitationStatus.EXPIRED, null);
    }

    /** The same write for an agency invitation (V109). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAgencyInvitationExpiredIfStillPending(String invitationId) {
        profileInvitationRepository.casUpdateStatus(invitationId, InvitationStatus.PENDING, InvitationStatus.EXPIRED, null);
    }
}
