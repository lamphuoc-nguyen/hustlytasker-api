package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewComment;

import java.time.LocalDateTime;
import java.util.List;

/** F07 C1c. RV D2 thêm {@code attachments}/{@code reactions} — rỗng (không null) khi comment không có gì. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentResponse {

    private String id;
    private String versionId;
    private String parentId;
    private String body;
    private Integer timecodeMs;
    private Integer durationMs;
    /** VX-E07 — the PDF page, from 1; null on video/image comments. */
    private Integer pageNumber;
    private Object annotation;
    private boolean internal;
    private String authorId;
    private String guestName;
    private LocalDateTime resolvedAt;
    private String resolvedById;
    private LocalDateTime editedAt;
    private LocalDateTime createdAt;
    @Builder.Default
    private List<CommentAttachmentResponse> attachments = List.of();
    @Builder.Default
    private List<CommentReactionResponse> reactions = List.of();
    /** RV E1 — comment do chính người đang xem tạo (nhân viên: {@code authorId}; khách: phiên của token gửi kèm). */
    private boolean mine;

    public static CommentResponse fromEntity(ReviewComment c) {
        return fromEntity(c, List.of(), List.of());
    }

    public static CommentResponse fromEntity(ReviewComment c,
                                             List<CommentAttachmentResponse> attachments,
                                             List<CommentReactionResponse> reactions) {
        return fromEntity(c, attachments, reactions, false);
    }

    public static CommentResponse fromEntity(ReviewComment c,
                                             List<CommentAttachmentResponse> attachments,
                                             List<CommentReactionResponse> reactions,
                                             boolean mine) {
        return CommentResponse.builder()
                .mine(mine)
                .id(c.getId())
                .versionId(c.getVersionId())
                .parentId(c.getParentId())
                .body(c.getBody())
                .timecodeMs(c.getTimecodeMs())
                .durationMs(c.getDurationMs())
                .pageNumber(c.getPageNumber())
                .annotation(c.getAnnotation())
                .internal(c.isInternal())
                .authorId(c.getAuthorId())
                .guestName(c.getGuestName())
                .resolvedAt(c.getResolvedAt())
                .resolvedById(c.getResolvedById())
                .editedAt(c.getEditedAt())
                .createdAt(c.getCreatedAt())
                .attachments(attachments)
                .reactions(reactions)
                .build();
    }
}
