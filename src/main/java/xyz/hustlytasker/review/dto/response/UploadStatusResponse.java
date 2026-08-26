package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;

import java.time.LocalDateTime;

/**
 * Trả về từ D3 ({@code GET /review/uploads/{id}}, sequence #31-32). Client poll 3s, tối đa 1h.
 *
 * <p><b>Cố ý KHÔNG chứa {@code muxPlaybackId}.</b> Playback id là một nửa của cặp khoá; nửa kia là
 * "vé xem" ngắn hạn. Trả playback id ra khỏi endpoint poll (được gọi rất nhiều, và sẽ còn được gọi
 * bởi các màn hình khác) là rải nó rộng hơn mức cần thiết. Ai muốn xem thì gọi endpoint phát vé —
 * ở đó quyền truy cập được kiểm lại và có audit.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UploadStatusResponse {

    private String uploadSessionId;
    private String assetId;
    private String versionId;
    private Integer versionNumber;
    private String fileName;
    private ReviewMediaKind mediaKind;
    private Long sizeBytes;
    private ReviewPipelineStatus pipelineStatus;
    private ReviewState reviewState;
    private String errorMessage;
    private LocalDateTime uploadedAt;
    private LocalDateTime readyAt;
    private LocalDateTime expiresAt;
    private LocalDateTime completedAt;
    private LocalDateTime abortedAt;
}
