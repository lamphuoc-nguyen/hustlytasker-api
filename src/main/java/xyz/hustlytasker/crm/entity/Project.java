package xyz.hustlytasker.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * F15 Giai đoạn B — mapping ĐẦU TIÊN của bảng {@code Project} (baseline DDL sẵn có,
 * {@code V1__baseline.sql:1147}, chưa từng có code Java nào chạm tới trước F15). Đối chiếu từng cột với
 * bảng "schema facts" của {@code F15_CRM_SHARELINK_CHECKLIST.md} §0.
 *
 * <p><b>Không kế thừa {@code BaseEntity}</b>: bảng chỉ có {@code createdAt}, KHÔNG có {@code updatedAt} —
 * cùng hình dạng {@code ClientShareLink} (F09) / {@code GuestSession} (F08). {@code ddl-auto: validate} sẽ
 * chết ngay lúc boot nếu thêm {@code updatedAt} vào đây.
 *
 * <p><b>{@code clientUserId} CỐ Ý CHƯA MAP</b> — cột FK sang identity khách ẩn danh của client portal
 * (F09), không diagram nào của F15 đọc/ghi nó (checklist §0 bảng schema facts). Bảy cột còn lại (kể cả
 * {@code createdAt}, mà class diagram không vẽ nhưng mọi list view đều cần) được map đủ.
 *
 * <p><b>{@code workspaceId} nullable, có {@code ON DELETE SET NULL}</b> — implement
 * {@link WorkspaceScopedEntity} để mọi repository method nhiều-dòng thêm sau ({@code crm} Giai đoạn C, khi
 * {@code createProject}/{@code getClientDetail} thật sự cần liệt kê) bị {@code WorkspaceScopedRepositoryTest}
 * buộc lọc {@code workspaceId} hoặc khai {@code @CrossWorkspaceQuery} — rào chắn đặt sẵn dù Giai đoạn B
 * chưa viết method nào dùng tới.
 */
@Entity
@Table(name = "\"Project\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Project implements WorkspaceScopedEntity {

    // DB dùng serial int (Project_id_seq), cùng hình dạng Client.id — KHÔNG phải text/UUID.
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", updatable = false, nullable = false)
    private Integer id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "code", columnDefinition = "text")
    private String code;

    /** {@code Project_clientId_fkey ON DELETE CASCADE} — xoá cứng một {@code Client} kéo theo mọi Project của nó. */
    @Column(name = "\"clientId\"", nullable = false)
    private Integer clientId;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"workspaceId\"", columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    // CỐ Ý CHƯA MAP: clientUserId — xem javadoc class.
}
