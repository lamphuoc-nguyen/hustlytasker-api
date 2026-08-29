package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

/**
 * F11 {@code getTaskMentionTargets(taskId, workspaceId, q)} — ứng viên @mention cho ô soạn bình luận, đã
 * lọc {@code role != CLIENT} ngay trong query nguồn (xem
 * {@link WorkspaceMemberRepository#searchMentionableMembers}).
 */
@Builder
public record MentionTargetResponse(
        String userId,
        String displayName,
        String username
) {
    public static MentionTargetResponse fromProjection(WorkspaceMemberRepository.MentionCandidate p) {
        return MentionTargetResponse.builder()
                .userId(p.getUserId())
                .displayName(p.getDisplayName())
                .username(p.getUsername())
                .build();
    }
}
