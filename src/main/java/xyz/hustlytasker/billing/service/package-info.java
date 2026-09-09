// F17 — NamedInterface cho Giai đoạn E: module khác (task, review, finance, portal, crm, tenant qua port) gọi
// `EntitlementsService.assertWriteAllowed / requireFeature` và các gate quota ở đây. Chiều phụ thuộc: X -> billing;
// `billing` không import module nào trong số đó (chỉ tenant/user/portal::audit/notification/auth/webhook), nên
// không vòng nào bị đóng — TRỪ `tenant`: billing -> tenant đã có, nên tenant -> billing::service sẽ đóng vòng;
// guard khôi phục Profile (pool đầy) phải đi qua port do `tenant` khai và `billing` implement (khuôn `tenant::audit`).
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.billing.service;
