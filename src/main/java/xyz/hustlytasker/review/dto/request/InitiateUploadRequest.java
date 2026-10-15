package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của C1 ({@code POST /review/uploads/initiate}) và C2 ({@code .../task-upload/initiate}).
 *
 * <p><b>Không có allow-list định dạng ở đây</b> — A4 chốt nhận mọi định dạng video vì Mux transcode
 * được. {@code mimeType} chỉ dùng để suy ra {@code mediaKind} và để đặt {@code Content-Type} khi ký
 * URL; nó do client khai nên KHÔNG được tin: người gác cổng thật là magic-byte sniff sau khi file đã
 * nằm trên R2 (sequence #33).
 *
 * <p><b>Không có trần dung lượng nghiệp vụ</b> — A5 chốt "no limit". Chỉ trần kỹ thuật của R2
 * (5TB/object, 10.000 part) được kiểm ở service.
 *
 * <p><b>Đích upload (RV H2, {@code Q-RV-15}):</b> chỉ C1 nhận {@link #folderId} HOẶC {@link #assetId}; gửi cả hai, kèm
 * {@code taskId}, hoặc gửi trên C2 ⇒ 400 {@code 1327}. Không gửi đích nào ⇒ như F06 (gốc, hoặc thư mục task nếu có
 * {@code taskId}).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitiateUploadRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    /**
     * Bắt buộc ở C2 (task-upload). Ở C1 thì tuỳ chọn: truyền vào thì asset nằm trong thư mục task và
     * {@code ReviewAsset.taskId} được gắn — task phải thuộc workspace ({@code RV-27}).
     */
    private String taskId;

    /**
     * RV H2 — thả vào một thư mục sống của workspace: file trùng tên (không phân biệt hoa thường) với asset sống trong
     * thư mục đó ⇒ version mới; không ⇒ asset mới mang tên file (giữ đuôi), {@code taskId} theo thư mục.
     */
    private String folderId;

    /**
     * RV H2 — up version mới thẳng vào asset này, KHÔNG tra tên (asset đổi tên / tên không đuôi vẫn nhận version).
     * {@code mimeType} phải cùng loại video/ảnh với asset ⇒ không thì 409 {@code 1328}.
     */
    private String assetId;

    /**
     * Video-review R6 (spec §3.7) — C1 only: {@link UploadIntent#NEW_ASSET} never stacks by name,
     * {@link UploadIntent#NEW_VERSION} requires {@link #assetId}. Absent = the name-match behaviour above. On C2 the
     * task's own asset is targeted by {@link #assetId} alone (an explicit new version of the task's output).
     */
    private UploadIntent intent;

    @NotBlank(message = "fileName không được để trống")
    private String fileName;

    @NotBlank(message = "mimeType không được để trống")
    private String mimeType;

    @NotNull(message = "sizeBytes không được để trống")
    @Positive(message = "sizeBytes phải lớn hơn 0")
    private Long sizeBytes;
}
