package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Spec v2 §3 — "quản lý (manager)" của một task, MỘT định nghĩa cho mọi thông báo/automation (E1/E1b, cron
 * quá hạn, T5, thông báo nhận/trả task ở chợ, quyết định của khách…). Thứ tự (QA VQ-16, catalogue [ADD-11]):
 * <ol>
 *   <li>{@code Task.managerId} — Manager của task (V76: người tạo chọn, mặc định chính người tạo) — chỉ khi người đó VẪN
 *       chọn được làm Manager ({@link #canBeManager}: OWNER/ADMIN đang hoạt động của workspace của task);</li>
 *   <li>không thì {@code Task.assignedById} (người giao) nếu còn là thành viên đang hoạt động (role nào cũng được — đúng
 *       §3, kể cả khi người giao cũng chính là Manager vừa bị hạ quyền);</li>
 *   <li>không thì MỌI OWNER/ADMIN đang hoạt động của workspace.</li>
 * </ol>
 * Một Manager đã rời workspace, bị khoá hay bị hạ xuống MEMBER rơi xuống bước sau, không làm câm task: một MEMBER không
 * mở được task không giao cho mình ({@code TaskAccessGuard}), nên để họ là người nhận duy nhất là không ai nhận.
 *
 * <p>Vì sao kiểm tra membership: người giao đã rời workspace mà vẫn nhận báo là lộ tin task của workspace
 * cũ, đồng thời không ai đang ở đó được báo — đúng kiểu im lặng F05 A3 từng gặp với {@code assignedById = null}
 * (xem {@link TaskAdminNotifier}). Trả về danh sách user id; loại actor ("không tự báo chính mình", §11) là
 * việc của nơi gửi.
 *
 * <p>"Đang hoạt động" = tài khoản không bị khoá hẳn: khoá tài khoản ({@code UserAdminServiceImpl.lock} → role
 * {@code LOCKED}) KHÔNG xoá hàng {@code WorkspaceMember}, nên chỉ nhìn membership thì thông báo (cả bản email) đi vào
 * một tài khoản không ai đọc được và không OWNER/ADMIN nào được báo. Role {@code CLIENT} toàn cục cũng bị khoá ở mọi
 * cửa ({@link User#isLockedAt}). Khoá TẠM sau 5 lần sai mật khẩu ({@code lockedUntil}) thì không tính: vài phút gõ sai
 * không làm ai thôi là quản lý, và nếu tính thì ai cũng gõ sai mật khẩu của người khác để đổi hướng thông báo được.
 */
@Component
@RequiredArgsConstructor
public class TaskManagerResolver {

    private static final Set<WorkspaceRole> ADMIN_ROLES = Set.of(WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;

    public List<String> managersOf(Task task) {
        if (task == null) {
            return List.of();
        }
        return managersOf(task.getWorkspaceId(), task.getManagerId(), task.getAssignedById());
    }

    /**
     * Biến thể theo id cho caller chỉ cầm event/hàng đọc (taskId/workspaceId/managerId/assignedById), không cần nạp lại
     * Task. Cả hai id đều có thể null.
     */
    public List<String> managersOf(String workspaceId, String managerId, String assignedById) {
        if (workspaceId == null) {
            return List.of();
        }
        // The Manager counts while they could still be picked (an active OWNER/ADMIN here) — the role is read now, so a
        // demotion takes effect from the next notice on.
        if (canBeManager(managerId, workspaceId)) {
            return List.of(managerId);
        }
        // Membership = còn hàng WorkspaceMember (rời/bị gỡ là xoá hàng, không có cờ inactive) — và tài khoản chưa bị khoá.
        if (isActiveMember(assignedById, workspaceId)) {
            return List.of(assignedById);
        }
        // Lọc role ngay trong query — cùng lý lẽ TaskAdminNotifier, không kéo cả roster về Java.
        List<String> admins = workspaceMemberRepository.findByWorkspaceIdAndRoleIn(workspaceId, ADMIN_ROLES).stream()
                .map(WorkspaceMember::getUserId)
                .distinct()
                .toList();
        if (admins.isEmpty()) {
            return List.of();
        }
        Set<String> active = userRepository.findAllById(admins).stream()
                .filter(TaskManagerResolver::isActive)
                .map(User::getId)
                .collect(Collectors.toSet());
        return admins.stream().filter(active::contains).toList();
    }

    /**
     * QA VQ-16 — who may be PICKED as a task's Manager (create, batch rows, admin update): an OWNER or ADMIN of the
     * workspace whose account is active (same "active" as above). A blank id is not a pick — callers treat it as none.
     */
    public boolean canBeManager(String userId, String workspaceId) {
        if (userId == null || userId.isBlank() || workspaceId == null) {
            return false;
        }
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId)
                .filter(m -> ADMIN_ROLES.contains(m.getRole()))
                .isPresent()
                && userRepository.findById(userId).filter(TaskManagerResolver::isActive).isPresent();
    }

    private boolean isActiveMember(String userId, String workspaceId) {
        return userId != null && workspaceMemberRepository.existsByUserIdAndWorkspaceId(userId, workspaceId)
                && userRepository.findById(userId).filter(TaskManagerResolver::isActive).isPresent();
    }

    /** Không bị khoá hẳn (xem javadoc class) — cùng tập role mà {@link User#isLockedAt} chặn ở mọi cửa đăng nhập. */
    static boolean isActive(User user) {
        return user.getRole() != UserRole.LOCKED && user.getRole() != UserRole.CLIENT;
    }
}
