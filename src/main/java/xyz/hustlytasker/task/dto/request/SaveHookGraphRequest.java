package xyz.hustlytasker.task.dto.request;

import lombok.*;

import java.util.Map;

// B3 (saveHookGraph/saveRawFootageMap, message #11-14, #23). manualGraph nhận JSON lồng nhau tuỳ ý
// từ client (legacy validate bằng Zod hookGraphSchema — dịch schema đó sang @Valid ở service, chưa
// làm ở DTO này). Dùng Map<String,Object> thay vì JsonNode của thư viện Jackson cụ thể nào — project
// có cả Jackson 2 (jjwt-jackson kéo theo) lẫn Jackson 3 (Spring Boot 4.1 auto-config) trên classpath
// cùng lúc (xem PROJECT_STATE.md §1 F01-7), Map là kiểu trung lập cả 2 converter đều bind được.
// Service tự serialize sang String trước khi ghi vào TaskRawFootage.manualGraph (A9: cột lưu String).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SaveHookGraphRequest {

    private Map<String, Object> manualGraph;

    private String sourceFolderUrl;
}
