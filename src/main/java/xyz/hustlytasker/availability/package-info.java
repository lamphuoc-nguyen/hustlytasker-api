// Availability — P1 · lịch rảnh/bận của nhân sự trong Workspace.
//
// ⚠️ BA BẢNG CỦA MODULE NÀY ĐÃ CÓ DDL TỪ `V1__baseline.sql` — ĐỪNG VIẾT MIGRATION TẠO CHÚNG.
// `DailyAvailability` (:674), `ScheduleException` (:1371), `ScheduleRule` (:1393), cộng enum
// `ScheduleExceptionType` (:217), khoá ngoại (:3862/:3870/:3878, :4398/:4406/:4414, :4422/:4430/:4438)
// và index (:2671/:2678/:2685, :3217/:3224, :3231/:3238/:3245). Cùng khuôn `analytics` của P4: map
// entity, không tạo bảng.
//
// Lượt P1 đầu tiên (2026-09-06) bỏ qua bước đối chiếu này và thêm `V16__p1_availability_tables.sql`
// tạo lại cả bốn đối tượng. Hậu quả KHÔNG dừng ở P1: Flyway chết ngay câu lệnh đầu
// (`type "ScheduleExceptionType" already exists`) ⇒ ứng dụng không boot và MỌI `@SpringBootTest`
// trong repo đỏ. V16 đã bị xoá 2026-09-07; nó chưa từng chạy thành công ở đâu (Postgres gói DDL
// trong transaction nên Flyway rollback sạch, không để lại hàng trong `flyway_schema_history`).
//
// Baseline còn CHẶT hơn thứ V16 định tạo, nên không có gì để bù:
// - `DailyAvailability` UNIQUE `(userId, date, workspaceId, profileId)` — khoá tự nhiên cho upsert.
// - `ScheduleRule` UNIQUE `(userId, dayOfWeek, workspaceId, profileId)` — cũng vậy.
// - `profileId` và `workspaceId` là `ON DELETE RESTRICT` (không phải CASCADE): xoá cứng một Profile
//   còn hàng ở ba bảng này sẽ NÉM. Đó chính là cái bẫy `OPEN_ITEMS` H1 đã ghi toạ độ sẵn.
//
// ⚠️ Cột jsonb tên là `schedule`, KHÔNG phải `schedule24slot` — xem javadoc trên
// `DailyAvailability.schedule24slot`.

// Danh sách dưới đây là ĐÚNG những gì module này import, không hơn. Lượt đầu khai
// `common::config` — một named interface KHÔNG TỒN TẠI (`common` chỉ expose `dto-response`,
// `entity`, `exception`, `repository`, `util`) ⇒ `ModulithTest` đỏ với "No named interface named
// 'config' found". Bean `Clock` inject được mà không cần cạnh nào: nó là bean, không phải kiểu của
// `common.config`. Cùng lượt đó, hai cạnh CÓ dùng thật lại thiếu: `tenant::entity`
// (`WorkspaceRole`) và `auth::security` (`CustomUserDetails`).
// `auth::service` giữ lại có chủ đích: Giai đoạn D cần `RateLimitService` ở đó.
@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {
        "common::entity",
        // Thêm 2026-09-07 cùng lượt vá IDOR: hai lệnh xoá nay ném
        // `AppException(ErrorCode.SCHEDULE_*_NOT_FOUND)` thay vì xoá trần.
        "common::exception",
        // Thêm 2026-09-08 (MỤC 4): controller nay bọc mọi response bằng `ApiResponse<T>`, đúng khuôn
        // phần còn lại của repo — trước đây trả DTO trần.
        "common::dto-response",
        "tenant::entity",
        // Thêm 2026-09-08: `profileId` của ba bảng P1 phải suy từ `Workspace.profileId`, nên tầng
        // service cần nạp `Workspace`. Cùng khuôn `task`/`analytics` đã khai cạnh này.
        "tenant::repository",
        "tenant::service",
        "auth::security",
        "auth::service",
        // AF A2.3 (2026-09-13): EntitlementsService.assertWriteAllowed trên năm đường ghi lịch — khoá ghi theo gói.
        "billing::service"
    }
)
package xyz.hustlytasker.availability;
