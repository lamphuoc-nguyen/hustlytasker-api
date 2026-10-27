// Cùng package với WorkspaceInvitationServiceImpl vì InvitationLazyExpiryWriter (1 dependency của
// nó) là package-private — mock được từ đây mà không phải nới visibility của production code.
package xyz.hustlytasker.tenant.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.Optional;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * F03-5: lời nhắn của người mời phải đi tới email. Trước khi vá, {@code notifyTarget} truyền cứng
 * {@code null} vào tham số {@code message} dù {@code request.getMessage()} đã được validate
 * {@code @Size(max=500)} và lưu xuống DB — người được mời không bao giờ đọc được lời nhắn.
 *
 * <p>Viết ở tầng unit (không phải integration) vì {@code sendWorkspaceInvitationEmail} là
 * {@code @Async}: verify qua Spring context sẽ racy, còn ở đây gọi trực tiếp nên tất định.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkspaceInvitationNotifyTest {

    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private WorkspaceInvitationRepository workspaceInvitationRepository;
    @Mock private ProfileAccessRepository profileAccessRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private UserRepository userRepository;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private ProfileAccessService profileAccessService;
    @Mock private RateLimitService rateLimitService;
    @Mock private EmailService emailService;
    @Mock private InvitationLazyExpiryWriter invitationLazyExpiryWriter;
    /**
     * F12 Giai đoạn C — {@code notifyTarget} không còn gọi {@code EmailService} thẳng, nó gọi qua cổng
     * gác preference. Không mock cổng thì field là null và test này NPE trước khi chạm tới thứ nó đo.
     */
    @Mock private NotificationEmailGate notificationEmailGate;

    // F17 F: inviteToWorkspace giờ gọi ProfileQuotaPort.assertWriteAllowed — thiếu mock này thì NPE.
    @Mock private xyz.hustlytasker.tenant.quota.ProfileQuotaPort profileQuotaPort;

    // QA S6 (BUG-S6-008): mỗi bước thành viên/lời mời ghi một dòng Activity log. Lời gọi được bọc best-effort nên
    // thiếu mock thì test vẫn xanh — khai ở đây để phụ thuộc mới là cố ý, không phải NPE bị nuốt.
    @Mock private xyz.hustlytasker.common.audit.AuditPort tenantAuditPort;
    // QA S6 (BUG-S6-005): getMyPendingInvitations đặt tên agency cho tấm thẻ người được mời đọc.
    @Mock private xyz.hustlytasker.tenant.repository.ProfileRepository profileRepository;

    @InjectMocks
    private WorkspaceInvitationServiceImpl service;

    @Test
    void inviteToWorkspace_passesInviterMessageThroughToEmail() {
        Workspace workspace = Workspace.builder()
                .id("ws1").name("Tháng 8/2026").profileId("p1").status(WorkspaceStatus.ACTIVE).build();
        User target = User.builder().id("u_target").username("target").email("target@example.com").build();
        User inviter = User.builder().id("u_caller").username("inviter").email("inviter@example.com").build();

        when(workspaceRepository.findById("ws1")).thenReturn(Optional.of(workspace));
        when(rateLimitService.isInviteCallerAllowed("u_caller")).thenReturn(true);
        when(rateLimitService.isInviteTargetAllowed("ws1", "u_target")).thenReturn(true);
        when(userRepository.findByEmailOrUsername("target")).thenReturn(Optional.of(target));
        when(userRepository.findById("u_caller")).thenReturn(Optional.of(inviter));
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("u_target", "ws1")).thenReturn(false);
        // Cùng Profile -> đi nhánh direct-add (nhánh ngắn nhất chạm tới notifyTarget).
        when(profileAccessRepository.findByUserIdAndProfileId("u_target", "p1")).thenReturn(
                Optional.of(ProfileAccess.builder().userId("u_target").profileId("p1").role(ProfileRole.USER).build()));
        when(workspaceInvitationRepository.findByWorkspaceIdAndInvitedUserIdAndStatus(
                "ws1", "u_target", InvitationStatus.PENDING)).thenReturn(Optional.empty());
        when(workspaceMemberRepository.save(any(WorkspaceMember.class))).thenAnswer(inv -> inv.getArgument(0));
        when(notificationRepository.saveAndFlush(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        // Cổng email thật resolve userId → User.email rồi gọi callback; ở đây thay bằng bản tối giản
        // gọi callback với địa chỉ của người được mời. Test này đo NỘI DUNG lá thư (F03-5: lời nhắn của
        // người mời có tới nơi không), không đo cái cổng — luật gác preference là việc của Giai đoạn D.
        when(notificationEmailGate.maybeSend(any(Notification.class), any())).thenAnswer(inv -> {
            Consumer<String> sender = inv.getArgument(1);
            sender.accept(target.getEmail());
            return true;
        });

        InviteToWorkspaceRequest request = new InviteToWorkspaceRequest();
        request.setUsernameOrEmail("target");
        request.setRole(WorkspaceRole.MEMBER);
        request.setMessage("Chào bạn, tham gia team nhé!");

        service.inviteToWorkspace("u_caller", "ws1", request);

        verify(emailService).sendWorkspaceInvitationEmail(
                eq("target@example.com"), eq("Tháng 8/2026"), eq("inviter"), eq("Chào bạn, tham gia team nhé!"));
        verify(emailService, never()).sendWorkspaceInvitationEmail(anyString(), anyString(), anyString(), isNull());
    }
}
