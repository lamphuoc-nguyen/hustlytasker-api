package xyz.hustlytasker.review.media;

/**
 * Metadata một asset Mux đã sẵn sàng, đủ để điền các cột tương ứng của {@code ReviewVersion}
 * (tương đương {@code extractReadyMeta} của bản Next.js cũ, sequence #37-38).
 *
 * <p><b>Trường nào cũng có thể null</b> trừ {@code assetId}. Mux không cam kết trả đủ mọi thứ cho
 * mọi input. Ghi null còn hơn bịa một giá trị mặc định rồi để người sau tưởng là đã đo được.
 *
 * <p><b>Không có codec ở đây, và đó là sự thật về API chứ không phải thiếu sót.</b> Bản đầu tiên của
 * record này mang {@code videoCodec}/{@code audioCodec} đọc từ {@code tracks[].codec}. Kiểm ngày
 * 2026-08-25 trên hai asset thật (một do phiên live tạo, một do hệ Next.js cũ tạo): track object của
 * Mux chỉ có {@code duration, id, max_frame_rate, max_height, max_width, type} cho video và
 * {@code id, language_code, max_channels, name, primary, status, type} cho audio — <b>không có
 * {@code codec} ở bất cứ đâu</b>, nên hai cột đó luôn null trong production. Codec của file gốc nằm
 * ở một endpoint khác; xem {@link MuxInputCodecs} và {@link MuxService#getInputCodecs(String)}.
 *
 * <p><b>{@code status} và {@code errorMessage} phục vụ đường ĐỐI CHIẾU</b> (janitor F3), không phải
 * đường webhook. Khi webhook tới, loại sự kiện đã nói rõ ready hay errored nên không ai đọc tới hai
 * trường này; nhưng khi janitor tự hỏi Mux "asset này giờ ra sao?" thì chúng là toàn bộ câu trả lời.
 */
public record MuxAssetInfo(
        String assetId,
        String playbackId,
        Integer durationMs,
        Integer width,
        Integer height,
        Integer fpsNumerator,
        Integer fpsDenominator,
        /** {@code preparing} / {@code ready} / {@code errored} — nguyên văn chuỗi Mux trả về. */
        String status,
        /** Chỉ có khi {@code status=errored}: {@code errors.messages[0]}. */
        String errorMessage
) {

    public static final String STATUS_READY = "ready";
    public static final String STATUS_ERRORED = "errored";

    public boolean isReady() {
        return STATUS_READY.equals(status);
    }

    public boolean isErrored() {
        return STATUS_ERRORED.equals(status);
    }
}
