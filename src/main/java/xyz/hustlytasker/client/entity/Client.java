package xyz.hustlytasker.client.entity;

import jakarta.persistence.*;
import lombok.*;

// A5 stopgap: Client thật có 16 cột (V1__baseline.sql:520 — aiScore, frictionIndex, tier,
// depositBalance, mergedIntoId, soft-delete...), thuộc CRM/Client-portal (F09/F10/F15), ngoài phạm
// vi F04. Chỉ map 3 cột tối thiểu F04 cần để validate Task.clientId (message #6) — module này chỉ
// ĐỌC, không có code path nào ghi/tạo/xoá Client. Mở rộng dần khi F09/F10/F15 build, cùng công thức
// stopgap của tenant.notification (F03 B0) / task.rank (F04 A7).
@Entity
@Table(name = "\"Client\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Client {

    // DB dùng serial int (Client_id_seq), KHÔNG phải text/UUID như mọi entity khác trong dự án.
    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private Integer id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;
}
