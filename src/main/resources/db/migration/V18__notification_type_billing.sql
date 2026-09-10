-- F17 D9 (Giai đoạn D, 2026-09-09): hai loại thông báo thanh toán — sắp hết dùng thử, thu tiền hỏng.
-- Khuôn V5 (F05 A10): DDL-only, migration riêng — Postgres cấm dùng giá trị vừa ADD VALUE trong cùng transaction.
-- Cả hai loại VƯỢT giờ im lặng + digest (NotificationBypassConfig) và gửi email KHÔNG kèm unsubscribe —
-- một thư "thẻ của bạn bị từ chối" bị giữ tới 8h sáng hay huỷ đăng ký được là một ca hỗ trợ, không phải tính năng.
ALTER TYPE public."NotificationType" ADD VALUE 'BILLING_TRIAL_ENDING';
ALTER TYPE public."NotificationType" ADD VALUE 'BILLING_PAYMENT_FAILED';
