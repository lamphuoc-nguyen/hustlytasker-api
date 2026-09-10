// Webhook — sổ cái sự kiện webhook dùng chung cho MỌI nhà cung cấp. Sinh ra ở F17 D5 (2026-09-09) bằng
// cách DỜI `WebhookEvent` + `WebhookEventRepository` ra khỏi `review` — đúng phương án (1) chốt 2026-09-02
// và đúng tiền lệ F13 dời `MonthlyRank` khỏi `task` sang `payroll` (N7).
//
// Vì sao là module riêng chứ không phải `common`: `common` không sở hữu bảng nào; bảng này có chủ, có
// migration, có sweep. Và vì sao không để nguyên ở `review`: F16 D8 đã tham số hoá `provider` ở MỌI query
// (idempotency `INSERT ... ON CONFLICT (id) DO NOTHING`, `markProcessed` CAS, sweep re-enqueue, dead-letter),
// nên khi provider thứ hai (`paddle`, F17) xuất hiện thì `billing -> review::*` là một cạnh sai ngữ nghĩa —
// billing không phụ thuộc review, nó phụ thuộc sổ cái webhook.
//
// MODULE NÀY SỞ HỮU 1 BẢNG: WebhookEvent (V1__baseline.sql; F16 D8 thêm sweep). Nguyên tắc A1 của F05 vẫn
// áp: chỉ module này (qua repository của nó) ghi vào bảng đó — `review` và `billing` gọi `insertIfAbsent` /
// `markProcessed`, không tự `save()`.
//
// Module không phụ thuộc module nào khác — cố ý. Nó là lá, để cả `review` lẫn `billing` cùng trỏ vào mà
// không đóng vòng.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "common::entity",
                "common::repository"
        }
)
package xyz.hustlytasker.webhook;
