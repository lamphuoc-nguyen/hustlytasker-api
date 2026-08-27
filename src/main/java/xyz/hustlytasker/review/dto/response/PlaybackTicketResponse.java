package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * "Vé xem" một video — bước 6 của luồng F06.
 *
 * <p>{@code playbackId} một mình KHÔNG mở được video: asset dùng playback policy {@code signed}, nên
 * Mux đòi kèm token. Token hết hạn thì client gọi lại endpoint này, không phải xin lại link chia sẻ.
 *
 * <p>{@code thumbnailToken} là vé riêng cho ảnh đại diện ({@code aud=t}) — Mux không cho dùng vé
 * video để lấy thumbnail.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlaybackTicketResponse {

    private String versionId;
    private String playbackId;
    private String token;
    private String thumbnailToken;
    private Instant expiresAt;
}
