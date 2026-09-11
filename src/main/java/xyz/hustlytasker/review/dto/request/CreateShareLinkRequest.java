package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

/**
 * RV F1 — body của {@code POST /api/v1/review/shares} (class diagram F07 {@code SharesService.createShareLink(input)}).
 *
 * <p>Bốn cờ vắng (null) nhận đúng mặc định của entity {@code ShareLink} (ERD): bình luận mở, tải xuống tắt, tải chỉ khi đã
 * duyệt, chỉ thấy bản hiện tại. {@code password} null/rỗng = link mở; có thì trim rồi 4–72 ký tự (kiểm ở service, 1313) và
 * cần tính năng {@code SHARE_LINK_PROTECTION} của gói (luật F15). {@code expiresAt} null = không hạn; quá khứ ⇒ 1312.
 * {@code assetIds} trùng nhau được gộp, giữ thứ tự xuất hiện đầu tiên.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateShareLinkRequest {

    @NotBlank
    private String workspaceId;

    @NotEmpty
    @Size(max = 20, message = "Một link chứa tối đa 20 mục")
    private List<@NotBlank String> assetIds;

    @Size(max = 120)
    private String name;

    // Boolean chứ không boolean: Jackson 3 bind qua constructor all-args của Lombok, trường vắng thành null và null vào
    // primitive là 400 "Cannot map null into type boolean". null = mặc định của entity (service quyết).
    private Boolean allowComments;

    private Boolean allowDownload;

    private Boolean downloadOnlyWhenApproved;

    private Boolean showAllVersions;

    private String password;

    private LocalDateTime expiresAt;
}
