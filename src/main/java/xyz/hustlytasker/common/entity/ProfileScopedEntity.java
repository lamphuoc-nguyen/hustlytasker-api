package xyz.hustlytasker.common.entity;

/**
 * F17 D13 (2026-09-03, mint 2026-09-09) — trục tenant THỨ HAI của lá chắn chống rò dữ liệu.
 *
 * <p>{@link WorkspaceScopedEntity} chỉ che entity có cột {@code workspaceId}. Thuê bao gắn vào
 * {@code Profile} (F17 D2), nên mọi entity của module {@code billing} nằm ngoài tấm lưới đó — và 5 entity
 * đã ship trước F17 cũng vậy ({@code Client}, {@code BillingProfile}, {@code BonusConfig},
 * {@code ClientShareLink}, {@code ProfileAccess}; xem {@code OPEN_ITEMS.md} §2, task riêng).
 *
 * <p>Entity implement interface này khai báo nó thuộc về đúng MỘT {@code Profile}, để
 * {@code WorkspaceScopedRepositoryTest} (trục thứ hai, cùng file) buộc MỌI repository query trả về nhiều
 * dòng của nó phải lọc {@code profileId} hoặc khai lý do bằng {@link xyz.hustlytasker.common.repository.CrossProfileQuery}.
 * Cơ chế enforce bằng reflection trong {@code mvn test}, y hệt trục workspace — xem lý do tại sao không dùng
 * Hibernate Filter ở comment đầu file test đó.
 *
 * <p>Với entity thuộc một POOL profile (Q-A2-3: một gói phủ 1/3/5 profile), {@code getProfileId()} trả về
 * profile SỞ HỮU (ownerProfileId) — query theo thành viên pool đi qua bảng {@code PlanSubscriptionMember},
 * bảng đó tự implement interface này với {@code profileId} của thành viên.
 */
public interface ProfileScopedEntity {

    String getProfileId();
}
