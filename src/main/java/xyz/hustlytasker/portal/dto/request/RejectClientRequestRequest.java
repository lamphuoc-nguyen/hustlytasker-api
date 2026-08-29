package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của {@code POST /api/v1/workspaces/{workspaceId}/client-requests/{requestId}/reject} — F10 msg#42-52.
 *
 * <p>{@code note} không {@code @NotBlank}: khác {@code RequestChangesRequest.feedback} (F09 C3, nơi diagram
 * đặt tên lỗi riêng {@code PORTAL_FEEDBACK_REQUIRED} cho trường hợp rỗng), sequence của F10 không vẽ nhánh
 * lỗi nào cho "note rỗng" — bắt buộc nó sẽ là luật tự đặt ra, không phải luật đọc từ diagram.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RejectClientRequestRequest {

    @Size(max = 10000, message = "Nội dung quá dài")
    private String note;
}
