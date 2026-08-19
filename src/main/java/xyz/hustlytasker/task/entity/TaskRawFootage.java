package xyz.hustlytasker.task.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.time.LocalDateTime;

// A9: veloxMap/manualGraph (jsonb) map như String thô + @JdbcTypeCode(SqlTypes.JSON) — lựa chọn đơn
// giản nhất trong 2 phương án đối chiếu ở checklist (String vs JsonNode). Đây là kiểu dữ liệu đầu
// tiên trong dự án không phải scalar — PHẢI có 1 test round-trip (ghi JSON lồng nhau → đọc lại →
// so sánh) trước khi tin tưởng mapping này, checklist A9 nhắc thẳng điều này.
@Entity
@Table(name = "\"TaskRawFootage\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskRawFootage extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    // Quan hệ 1-1 với Task (UNIQUE INDEX "TaskRawFootage_taskId_key", ON DELETE CASCADE ở DB) —
    // lưu plain FK id, không dùng @OneToOne, đúng quy ước toàn dự án (không JPA relation).
    @Column(name = "\"taskId\"", nullable = false, columnDefinition = "text")
    private String taskId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"displayType\"", nullable = false)
    private RawFootageDisplayType displayType = RawFootageDisplayType.PER_LINK;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"veloxMap\"", columnDefinition = "jsonb")
    private String veloxMap;

    @Column(name = "\"sourceFolderUrl\"", columnDefinition = "text")
    private String sourceFolderUrl;

    @Column(name = "\"scannedAt\"")
    private LocalDateTime scannedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"manualGraph\"", columnDefinition = "jsonb")
    private String manualGraph;
}
