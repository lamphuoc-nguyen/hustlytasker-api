package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;

// AF F6 (D-AF-27) — người màn Velox gợi ý giao task: MEMBER mà đường giao việc sẽ nhận, ít task mở nhất.
@Data
@Builder
public class AssigneeSuggestionResponse {
    private String userId;
    private String username;
    private String displayName;
    private String avatarUrl;
    private long openTaskCount;
}
