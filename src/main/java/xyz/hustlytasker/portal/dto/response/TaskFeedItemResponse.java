package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F11 — một dòng trong feed hoạt động của Task, hoặc là một {@link StaffCommentResponse} hoặc là một
 * {@link TaskActivityEventResponse}, gộp chung và sắp theo {@code createdAt}. Đúng một trong hai trường
 * {@code comment}/{@code event} khác null, phân biệt bằng {@code type} — record phẳng thay vì interface
 * niêm phong (sealed) vì dự án này chưa dùng sealed interface ở đâu khác, và một discriminator field vẫn đủ
 * rõ cho một wrapper 2 nhánh.
 */
@Builder
public record TaskFeedItemResponse(
        Type type,
        LocalDateTime createdAt,
        StaffCommentResponse comment,
        TaskActivityEventResponse event
) {
    public enum Type {
        COMMENT,
        EVENT
    }

    public static TaskFeedItemResponse ofComment(StaffCommentResponse comment) {
        return TaskFeedItemResponse.builder()
                .type(Type.COMMENT)
                .createdAt(comment.createdAt())
                .comment(comment)
                .build();
    }

    public static TaskFeedItemResponse ofEvent(TaskActivityEventResponse event) {
        return TaskFeedItemResponse.builder()
                .type(Type.EVENT)
                .createdAt(event.createdAt())
                .event(event)
                .build();
    }

    @Builder
    public record Feed(List<TaskFeedItemResponse> items) {
    }
}
