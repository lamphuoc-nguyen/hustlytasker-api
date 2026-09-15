package xyz.hustlytasker.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * AF G4 (OPEN_ITEMS N48 (4), D-AF-34) — mẫu giá: một cặp {@code priceUSD}/{@code wageVND} đặt tên, để điền nhanh hai ô giá của form
 * tạo task ({@code PriceTemplateSelector.tsx} hệ cũ). Không có công thức, không liên quan {@code PricingRule}.
 *
 * <p>Map đúng 7 cột {@code V1__baseline.sql:1065-1073}. <b>Không</b> kế thừa {@code BaseEntity}: bảng không có cột {@code updatedAt}
 * (Hibernate {@code validate} sẽ từ chối), và mẫu giá không có đường sửa (hệ cũ cũng không — chỉ tạo/xoá). {@code createdAt} có
 * default DB nhưng entity vẫn tự điền ở {@link #onCreate()} để giá trị có mặt ngay trong response của lượt tạo.
 *
 * <p>{@code priceUSD}/{@code wageVND} là {@code double precision} NULL trong DDL ⇒ {@code Double} nullable, giữ nguyên kiểu cột
 * (không đổi sang numeric — bảng đang có 7 hàng thật). Đo Neon 2026-09-14: 7 hàng / 3 workspace, 1 hàng {@code wageVND} NULL.
 * Trần 15 hàng mỗi workspace (hệ cũ) giữ ở {@code PriceTemplateServiceImpl} bằng advisory lock theo workspace.
 */
@Entity
@Table(name = "\"PriceTemplate\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PriceTemplate implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "\"priceUSD\"")
    private Double priceUSD;

    @Column(name = "\"wageVND\"")
    private Double wageVND;

    @Builder.Default
    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder = 0;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
