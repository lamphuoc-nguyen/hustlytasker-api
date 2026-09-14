package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;

// AF F6 (D-AF-26) — ghi chú (notesVi) mới nhất của một client để màn Velox "kế thừa". sourceDate = ngày TẠO task nguồn (yyyy-MM-dd):
// updatedAt của Task không di chuyển sau lúc tạo (AF-20).
@Data
@Builder
public class LastTaskNoteResponse {
    private String note;
    private String sourceTaskId;
    private String sourceTitle;
    private String sourceWorkspaceId;
    private String sourceWorkspaceName;
    private String sourceClientName;
    private String sourceDate;
}
