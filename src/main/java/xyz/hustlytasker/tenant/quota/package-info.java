// F17 Giai đoạn E — port do `tenant` khai, `billing` implement (`billing.tenant.TenantQuotaPortAdapter`). Cùng khuôn
// và cùng lý do với `tenant::audit`: `billing -> tenant` đã có (Profile là điểm gắn thuê bao), nên `tenant ->
// billing::service` sẽ đóng vòng. Ba lời gọi của tenant đi qua đây: khoá ghi khi tạo workspace, trần ghế lúc ghế
// được TIÊU (accept lời mời, cấp ProfileAccess chéo team), và feature MARKETPLACE_PUBLISH khi mở chợ.
@org.springframework.modulith.NamedInterface("quota")
package xyz.hustlytasker.tenant.quota;
