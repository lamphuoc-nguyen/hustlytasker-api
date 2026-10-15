package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.CreateTagRequest;
import xyz.hustlytasker.task.dto.request.SetTaskTagsRequest;
import xyz.hustlytasker.task.dto.request.UpdateTagRequest;
import xyz.hustlytasker.task.dto.response.TagCategoryResponse;
import xyz.hustlytasker.task.service.TagService;

import java.util.List;

/**
 * P8 Giai đoạn E — thư viện tag và gán tag cho task.
 *
 * <p>Hai nhóm đường dẫn có chủ đích: tag của thư viện gắn với <b>workspace</b> (tag là tài sản của
 * một người trong một workspace), còn gán tag gắn với <b>task</b>. Đường dẫn task không mang
 * {@code workspaceId} vì workspace được đọc RA TỪ hàng {@code Task} — nhận nó từ client sẽ tạo ra
 * đúng một tham số mà kẻ tấn công có thể nói dối.
 *
 * <p>⚠️ Guard KHÔNG đồng nhất giữa các động từ: đọc là MEMBER, ghi là ADMIN. Bảng đầy đủ ở javadoc
 * {@code TagService}; mục E6 của checklist ghi nhầm cả bốn động từ thành ADMIN ({@code P8-14}).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Tag API", description = "P8 · Thư viện tag và gán tag cho task")
public class TagController {

    private final TagService tagService;
    private final xyz.hustlytasker.task.service.TaskTableFieldsService tableFields;

    public record TagChange(@jakarta.validation.constraints.NotNull Boolean present) {}

    @PatchMapping("/api/v1/tasks/{taskId}/tags/{tagId}")
    public ResponseEntity<ApiResponse<List<TagCategoryResponse>>> changeTag(
            @PathVariable String taskId, @PathVariable String tagId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @jakarta.validation.Valid @RequestBody TagChange request) {
        return ResponseEntity.ok(ApiResponse.success(tableFields.changeTag(userId, taskId, tagId, request.present())));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/tags")
    @Operation(summary = "E6: Thư viện tag của chính mình trong workspace (MEMBER trở lên), cũ nhất trước")
    public ResponseEntity<ApiResponse<List<TagCategoryResponse>>> getTagsForUser(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(tagService.getTagsForUser(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tags")
    @Operation(
            summary = "E6/E7: Tạo tag (ADMIN trở lên)",
            description = """
                    Trần 15 tag đếm theo TÀI KHOẢN (cộng dồn qua mọi workspace), không phải theo
                    workspace. Tên tag bị trim, không được rỗng, tối đa 30 ký tự, và không được trùng
                    tên tag đã có của chính mình (không phân biệt hoa thường).

                    Thứ tự kiểm: trần 15 trước, trùng tên sau — người đã đủ 15 tag nhận thông báo về
                    giới hạn chứ không phải về trùng tên.""")
    public ResponseEntity<ApiResponse<TagCategoryResponse>> createTag(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody CreateTagRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(tagService.createTag(userId, workspaceId, request)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/tags/{tagId}")
    @Operation(
            summary = "E6: Đổi tên tag (ADMIN trở lên, và chỉ tag của chính mình)",
            description = """
                    ADMIN của workspace vẫn KHÔNG sửa được tag của người khác — thư viện tag thuộc về
                    từng người, không phải tài sản chung của workspace.

                    Đường sửa chỉ kiểm tên rỗng: KHÔNG có trần 30 ký tự và KHÔNG có guard trùng tên
                    (giữ đúng hệ cũ — xem javadoc UpdateTagRequest).""")
    public ResponseEntity<ApiResponse<TagCategoryResponse>> updateTag(
            @PathVariable String workspaceId,
            @PathVariable String tagId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody UpdateTagRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                tagService.updateTag(userId, workspaceId, tagId, request)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/tags/{tagId}")
    @Operation(
            summary = "E6: Xoá tag (ADMIN trở lên, và chỉ tag của chính mình)",
            description = "Mọi liên kết TaskTag của tag này bị xoá theo, do FK ON DELETE CASCADE.")
    public ResponseEntity<ApiResponse<Void>> deleteTag(
            @PathVariable String workspaceId,
            @PathVariable String tagId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        tagService.deleteTag(userId, workspaceId, tagId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/api/v1/tasks/{taskId}/tags")
    @Operation(summary = "E8: Tag hiện có của một task (MEMBER trở lên của workspace chứa task)")
    public ResponseEntity<ApiResponse<List<TagCategoryResponse>>> getTaskTags(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(tagService.getTaskTags(userId, taskId)));
    }

    @PutMapping("/api/v1/tasks/{taskId}/tags")
    @Operation(
            summary = "E8: THAY THẾ toàn bộ tập tag của một task (ADMIN trở lên của workspace chứa task)",
            description = """
                    PUT chứ không PATCH, có chủ đích: đây là thay thế toàn bộ (deleteMany +
                    createMany trong một transaction), không phải thêm/bớt từng cái. Gửi danh sách
                    rỗng nghĩa là gỡ hết tag.

                    Mọi tagCategoryId phải là tag của CHÍNH người gọi; id trùng lặp trong danh sách
                    được khử trước khi ghi.""")
    public ResponseEntity<ApiResponse<List<TagCategoryResponse>>> setTaskTags(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody SetTaskTagsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(tagService.setTaskTags(userId, taskId, request)));
    }
}
