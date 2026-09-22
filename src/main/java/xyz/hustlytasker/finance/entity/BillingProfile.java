package xyz.hustlytasker.finance.entity;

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
import xyz.hustlytasker.common.entity.BaseEntity;

/**
 * F14 · thông tin ngân hàng dùng để phát hành hoá đơn ({@code V1__baseline.sql:481}) — bảng hoàn toàn mới
 * với Java, chưa từng có entity/repository nào map trước F14.
 *
 * <p><b>Profile-scoped, KHÔNG Workspace-scoped</b> — không có cột {@code workspaceId} nào trên baseline
 * (đúng hình dạng {@code BonusConfig} của F13 D9). Đọc theo {@code profileId} sau khi resolve qua
 * {@code Workspace.profileId} (nullable — F13 D9/§0 đã ghi lỗ hổng này, F14 tái sử dụng
 * {@code PAYROLL_PROFILE_UNRESOLVED}/1203 thay vì mint mã trùng).
 *
 * <p>Mapped 12/13 cột baseline: <b>{@code address} mapped dù class diagram không vẽ</b> — checklist §0/schema
 * facts: {@code OpenPdfInvoiceRenderer.paymentInformation} ĐÃ đọc {@code b.address()} từ trước (F09), bỏ
 * trống cột này sẽ khiến dòng "Bank Address" trên PDF im lặng biến mất mãi mãi. {@code notes} deliberately
 * KHÔNG map — không code path nào (kể cả renderer) từng cần đọc nó.
 */
@Entity
@Table(name = "\"BillingProfile\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
// OC D10 (OPEN_ITEMS N16): Profile-scoped ⇒ khai ProfileScopedEntity cho trục thứ hai của WorkspaceScopedRepositoryTest.
public class BillingProfile extends BaseEntity implements xyz.hustlytasker.common.entity.ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileName\"", nullable = false, columnDefinition = "text")
    private String profileName;

    @Column(name = "\"beneficiaryName\"", nullable = false, columnDefinition = "text")
    private String beneficiaryName;

    @Column(name = "\"bankName\"", nullable = false, columnDefinition = "text")
    private String bankName;

    @Column(name = "\"accountNumber\"", nullable = false, columnDefinition = "text")
    private String accountNumber;

    @Column(name = "\"swiftCode\"", columnDefinition = "text")
    private String swiftCode;

    /** Undrawn trên class diagram nhưng ĐÃ đọc bởi {@code OpenPdfInvoiceRenderer} — xem javadoc class. */
    @Column(name = "address", columnDefinition = "text")
    private String address;

    @Builder.Default
    @Column(name = "\"isDefault\"", nullable = false)
    private Boolean isDefault = false;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Column(name = "currency", columnDefinition = "text")
    private String currency = "$";

    // CỐ Ý CHƯA MAP: notes — không code path nào (kể cả OpenPdfInvoiceRenderer) đọc cột này.
}
