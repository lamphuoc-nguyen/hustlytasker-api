package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * F15 Giai đoạn G — {@code getClientDetail} (D11, checklist Giai đoạn F). Mở rộng
 * {@link ClientResponse}'s trường ACTIVE-only bằng ba trường trước đây cố ý vắng mặt
 * ({@link #deletedAt}/{@link #hardDeleteAfter}/{@link #mergedIntoId}) — hoạt động với MỌI status, không chỉ
 * ACTIVE như {@code getClients}. {@link #subsidiaries} giữ cùng giới hạn 1 cấp của {@code getClients}.
 * {@link #projects} nested (D11 — Project trivial, cùng module); Task CỐ Ý KHÔNG nested lượt này (D11 —
 * cần hình dạng riêng: phân trang/lọc status/assignee, ngoài phạm vi một view chi tiết tối giản).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientDetailResponse {

    private Integer id;
    private String name;
    private Integer parentId;
    private String status;
    private String tier;
    private Integer inputQuality;
    private Integer paymentRating;
    private BigDecimal depositBalance;
    private LocalDateTime deletedAt;
    private LocalDateTime hardDeleteAfter;
    private Integer mergedIntoId;
    private List<ClientResponse> subsidiaries;
    private List<ProjectSummaryResponse> projects;
}
