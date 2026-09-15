package xyz.hustlytasker.review.media;

/**
 * Cửa duy nhất của F06 nói chuyện với Mux Video API (nhà máy nén + rạp chiếu).
 *
 * <p>Phân vai với {@code R2Storage} — đừng trộn hai thứ này:
 * <ul>
 *   <li><b>R2</b> giữ bản gốc editor up lên. Rẻ, bền, nhưng không phát được: không adaptive bitrate,
 *       không đổi chất lượng theo mạng người xem, không thumbnail.</li>
 *   <li><b>Mux</b> tự kéo bản gốc từ presigned R2 URL, nén thành nhiều rendition, phát trực tuyến,
 *       và khoá lại bằng signed playback.</li>
 * </ul>
 * Mất Mux thì vẫn còn bản gốc trên R2 để xử lý lại; không có R2 thì Mux chẳng có gì để kéo.
 *
 * <p><b>Byte không đi qua VPS ở đây cũng vậy:</b> ta chỉ đưa cho Mux một cái URL, Mux tự tải.
 */
public interface MuxService {

    /**
     * Tạo asset từ URL bản gốc trên R2 (sequence #36). Asset luôn dùng playback policy
     * {@code signed} — xem {@link MuxPlaybackTokenIssuer} để biết vì sao.
     *
     * @param inputUrl    presigned GET URL của R2, TTL phải dài hơn thời gian Mux xếp hàng + tải về
     * @param passthrough {@code ReviewVersion.id} — Mux trả lại nguyên vẹn trong webhook, là dây nối
     *                    duy nhất giữa sự kiện của Mux và hàng dữ liệu của ta
     * @return muxAssetId
     */
    String createAssetFromUrl(String inputUrl, String passthrough, MuxEncodeProfile profile);

    /**
     * Đọc lại asset khi cần đối chiếu (janitor, hoặc webhook đến mà thiếu trường).
     * Không phải đường đi chính: đường chính là webhook {@code video.asset.ready} đẩy sang.
     */
    MuxAssetInfo getAsset(String muxAssetId);

    /**
     * Codec của <b>file gốc</b>, đọc từ {@code GET /video/v1/assets/{id}/input-info}.
     *
     * <p>Phải là một lời gọi riêng vì asset object không mang codec — xem {@link MuxAssetInfo}.
     * Đây là lời gọi Mux thứ ba và cũng là lời gọi duy nhất <b>không quan trọng</b>: nó chỉ điền hai
     * cột metadata. Vì thế bản thật <b>nuốt mọi lỗi</b> và trả {@link MuxInputCodecs#UNKNOWN} thay vì
     * ném — khác hẳn {@link #createAssetFromUrl}, nơi lỗi mạng phải nổi lên để sự kiện bền retry.
     * Lý do khác nhau: ở đây video ĐÃ sẵn sàng và xem được rồi; để codec null còn hơn chặn READY,
     * hoặc tệ hơn, làm cả webhook retry vô hạn chỉ vì một trường trang trí.
     */
    MuxInputCodecs getInputCodecs(String muxAssetId);

    /**
     * Xoá hẳn một asset khỏi Mux — {@code MuxLib.deleteMuxAsset} của class diagram F16.
     *
     * <p><b>Đây là method DUY NHẤT của interface này không hoàn tác được, và hiện giờ KHÔNG CÓ đường
     * chạy nào trong production gọi tới nó.</b> Caller duy nhất là
     * {@code ReviewTrashPurgeService} ở chế độ {@code EXECUTE}, mà scheduler luôn truyền
     * {@code DRY_RUN} (F16 D9.4 / {@code OPEN_ITEMS.md} <b>H16</b>). Nó tồn tại vì D9 yêu cầu dựng đủ hình
     * dạng của purge — kể cả phần sẽ chạy sau này — chứ không phải một nửa chạy được và một nửa phải viết
     * vội vào ngày ai đó bật.
     *
     * <p><b>Phải idempotent:</b> xoá một asset không còn tồn tại là no-op, không được ném — cùng hợp đồng
     * {@code R2Storage.deleteObject} đã nhận. Lý do: nó chạy <b>sau khi transaction đã commit</b> (D9.1),
     * nên một lượt chạy lại không được biến "đã dọn xong" thành một lỗi.
     */
    void deleteAsset(String muxAssetId);
}
