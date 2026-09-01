package xyz.hustlytasker.client.service;

import xyz.hustlytasker.client.entity.Client;

/**
 * F15 D1 (2026-09-01) — cổng ghi INSERT đầu tiên vào bảng {@code Client} (khác {@link ClientBillingService},
 * vốn chỉ UPDATE một cột sẵn có). {@code client} sở hữu bảng này; module {@code crm} (CrmActions) muốn tạo
 * một {@code Client} mới PHẢI gọi qua đây, không được mở {@code client::repository} rồi tự
 * {@code save()} — đúng nguyên tắc A1 (F05), cùng khuôn {@code ClientBillingService} (F14 D2).
 *
 * <p><b>Đây là cổng ghi thuần, KHÔNG PHẢI cổng validate</b> — cùng nguyên tắc javadoc
 * {@link ClientBillingService#deductForInvoice} đã nêu. Khoá advisory
 * ({@code pg_advisory_xact_lock}, msg#14), kiểm tra parent còn ACTIVE, và chống trùng tên cùng cấp
 * (msg#15, D5 của checklist F15) đều là việc của {@code CrmActions.createClient} (module {@code crm}) TRƯỚC
 * khi gọi method này — {@code crm} đã có sẵn quyền đọc {@code client::repository} để tự làm các kiểm tra
 * đó (D1). Method ở đây chỉ còn lại đúng một câu {@code INSERT}.
 *
 * <p>Hiện tại chỉ có đúng một method — {@code createClient} là hành động DUY NHẤT trong 11 method của
 * {@code CrmActions} có sequence coverage đầy đủ (checklist §1 D3); chín method còn lại
 * (updateClient/deleteClient/restoreClient/permanentlyDeleteClient/mergeClientIntoParent/unmergeClient/…)
 * cố ý CHƯA có chữ ký ở đây — mỗi cái sẽ là một quyết định ghi lại riêng khi Giai đoạn C của F15 chạm tới
 * (D3), không đoán trước hình dạng ghi từ mỗi tên method.
 */
public interface ClientAdminService {

    /**
     * msg#18-19 — tạo một {@code Client} mới, status {@code ACTIVE} mặc định, {@code depositBalance}
     * dùng default {@code ZERO} sẵn có của entity. {@code profileId} là khoá scope thật được lưu (đúng
     * schema facts F15 §0: {@code Client} ở lại Profile-scoped) — {@code workspaceId} KHÔNG phải tham số
     * ở đây vì cột đó cố ý không map (§0); {@code crm} tự resolve {@code workspaceId -> profileId} trước
     * khi gọi, cùng khuôn {@code FinanceProfileResolver} của F14.
     */
    Client createClient(String name, Integer parentId, String profileId);
}
