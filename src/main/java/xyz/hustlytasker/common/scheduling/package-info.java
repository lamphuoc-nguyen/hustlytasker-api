// OC E1 (Q-OC-17 = a, 2026-09-23) — NamedInterface `common::scheduling`: khoá "một instance chạy một lượt" cho các job
// `@Scheduled` phá huỷ hoặc gọi mạng (`ScheduledJobLock`). Chỉ helper, không entity/repository; `common` không phụ thuộc
// module nào nên cạnh `X -> common::scheduling` không bao giờ đóng vòng.
@org.springframework.modulith.NamedInterface("scheduling")
package xyz.hustlytasker.common.scheduling;
