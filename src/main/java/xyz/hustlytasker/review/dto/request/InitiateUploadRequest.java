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
     * Chỉ dùng cho C2 (task-upload). Ở C1 để null; truyền vào thì asset sẽ nằm trong
     * {@code /Tasks/{taskId}} và {@code ReviewAsset.taskId} được gắn.
     */
    private String taskId;

    @NotBlank(message = "fileName không được để trống")
    private String fileName;

    @NotBlank(message = "mimeType không được để trống")
    private String mimeType;

    @NotNull(message = "sizeBytes không được để trống")
    @Positive(message = "sizeBytes phải lớn hơn 0")
    private Long sizeBytes;
}
