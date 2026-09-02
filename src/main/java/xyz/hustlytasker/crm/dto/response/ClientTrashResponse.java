package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * F15 Giai đoạn G — {@code getTrashedClients} (D11, checklist Giai đoạn F). Danh sách phẳng, không cây —
 * đúng ba trường {@link xyz.hustlytasker.crm.dto.response.ClientResponse}'s javadoc đã dự đoán là chỉ có ý
 * nghĩa cho màn Thùng rác: {@link #deletedAt}/{@link #hardDeleteAfter}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientTrashResponse {

    private Integer id;
    private String name;
    private Integer parentId;
    private String status;
    private LocalDateTime deletedAt;
    private LocalDateTime hardDeleteAfter;
}
