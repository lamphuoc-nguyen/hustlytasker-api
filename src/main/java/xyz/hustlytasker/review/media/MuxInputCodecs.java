package xyz.hustlytasker.review.media;

/**
 * Codec của <b>file gốc</b> editor đã up, đọc từ {@code GET /video/v1/assets/{id}/input-info}.
 *
 * <p><b>Vì sao tách khỏi {@link MuxAssetInfo}:</b> hai thứ này đến từ hai endpoint khác nhau và mô
 * tả hai file khác nhau. Asset object mô tả bản Mux ĐÃ NÉN (và không hề nói gì về codec);
 * {@code input-info} mô tả bản gốc nằm trên R2 — đúng thứ cột {@code videoCodec}/{@code audioCodec}
 * của {@code ReviewVersion} muốn ghi lại, vì đó là file editor sẽ tải về nếu cần dựng lại.
 *
 * <p>Cả hai trường đều có thể null: {@code input-info} có thể chưa sẵn sàng, có thể lỗi mạng, và
 * video không tiếng thì đơn giản là không có track audio. Null ở đây <b>không bao giờ</b> được phép
 * chặn version chuyển sang READY — video vẫn xem được, codec chỉ là metadata.
 */
public record MuxInputCodecs(String videoCodec, String audioCodec) {

    public static final MuxInputCodecs UNKNOWN = new MuxInputCodecs(null, null);
}
