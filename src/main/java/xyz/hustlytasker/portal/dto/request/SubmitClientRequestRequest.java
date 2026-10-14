package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Body của {@code POST /api/v1/portal/share/{token}/requests} — F09 D1, cụm 4 (msg#34-44).
 *
 * <p>{@code workspaceId} = "period" ({@code Tháng M/YYYY}), {@code clientId} = "brand" (sub-client, null =
 * dùng {@code scope.rootClientId()}) — xem §3 cụm 4 decode của checklist về vì sao hai id này mang tên
 * client-facing khác trên diagram.
 *
 * <p>Payroll period round B: {@code workspaceId} is one of the snapshot's {@code workspaces} (the wizard's picker). The
 * snapshot's {@code periods} are payroll periods now — their ids are NOT workspace ids and are refused here (1180).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubmitClientRequestRequest {

    @NotBlank(message = "Vui lòng chọn kỳ làm việc")
    private String workspaceId;

    /** Brand/sub-client — null = client gốc của link. */
    private Integer clientId;

    @NotBlank(message = "Vui lòng nhập tiêu đề")
    @Size(max = 500)
    private String title;

    @Size(max = 5000)
    private String videoList;

    @Size(max = 200)
    private String desiredType;

    private LocalDateTime desiredDeadline;

    @Size(max = 5000)
    private String rawFootage;

    @Size(max = 2000)
    private String collectFile;

    @Size(max = 5000)
    private String bRoll;

    @Size(max = 5000)
    private String refs;

    @Size(max = 2000)
    private String submitFolder;

    @Size(max = 20000)
    private String script;

    @Size(max = 5000)
    private String notes;
}
