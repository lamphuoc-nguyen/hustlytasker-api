package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * F15 Giai đoạn G — {@code getClientDetail} (D11, checklist Giai đoạn F): mỗi {@code Project} của client
 * được drill-in, rút gọn còn 4 trường hiển thị được — không có trường nào của {@code Project} cần validate
 * hay che giấu ở view chỉ-đọc này.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectSummaryResponse {

    private Integer id;
    private String name;
    private String code;
    private LocalDateTime createdAt;
}
