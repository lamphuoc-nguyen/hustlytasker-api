package xyz.hustlytasker.billing.service;

/**
 * OC F1 (BG6) — nơi DUY NHẤT trả lời "khách của profile này thấy thương hiệu của ai". Sống ở {@code billing} vì câu trả
 * lời cần cả {@code Profile} (billing → tenant đã có) lẫn gói cước; mọi module gọi (review, portal, crm, finance, payroll)
 * đã khai {@code billing::service} nên không mở thêm phụ thuộc nào (D-OC-1).
 *
 * <p><b>Luật white-label (D-OC-2, Q-OC-20):</b> đúng điều kiện {@link EntitlementsService#requireFeature} sẽ cho qua với
 * {@code WHITE_LABEL}, nhưng trả boolean thay vì ném — chưa tới mốc cưỡng chế thì mọi agency đều được giấu dấu; sau mốc
 * đó thì cần gói có cờ và không LOCKED. Không đọc cờ thẳng như BG3 đọc {@code videoQuality}: profile chưa có dòng thuê
 * bao nào có {@code features} rỗng, nên cách đó sẽ in dấu HustlyTasker cho mọi agency trước ngày thu phí.
 */
public interface AgencyBrandService {

    AgencyBrand forProfile(String profileId);

    /** Qua {@code Workspace.profileId}; workspace không có hoặc không thuộc profile nào ⇒ {@link AgencyBrand#unknown()}. */
    AgencyBrand forWorkspace(String workspaceId);
}
