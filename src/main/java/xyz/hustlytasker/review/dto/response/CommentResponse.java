package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewComment;

import java.time.LocalDateTime;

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
    private Object annotation;
    private boolean internal;
    private String authorId;
    private String guestName;
    private LocalDateTime resolvedAt;
    private String resolvedById;
    private LocalDateTime editedAt;
    private LocalDateTime createdAt;

    public static CommentResponse fromEntity(ReviewComment c) {
        return CommentResponse.builder()
                .id(c.getId())
                .versionId(c.getVersionId())
                .parentId(c.getParentId())
                .body(c.getBody())
                .timecodeMs(c.getTimecodeMs())
                .durationMs(c.getDurationMs())
                .annotation(c.getAnnotation())
                .internal(c.isInternal())
                .authorId(c.getAuthorId())
                .guestName(c.getGuestName())
                .resolvedAt(c.getResolvedAt())
                .resolvedById(c.getResolvedById())
                .editedAt(c.getEditedAt())
                .createdAt(c.getCreatedAt())
                .build();
    }
}
