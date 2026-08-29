package xyz.hustlytasker.portal.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * F11 {@code assignTaskComment(commentId, workspaceId, assigneeUserId)}. {@code assigneeUserId} nullable
 * theo đúng nghĩa của diagram — {@code null} là "bỏ giao việc" (2 cạnh unassign khác nhau ở state diagram
 * §4, tuỳ trạng thái xuất phát là mở hay đã xử lý), không phải giá trị thiếu do quên truyền.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AssignTaskCommentRequest {

    private String assigneeUserId;
}
