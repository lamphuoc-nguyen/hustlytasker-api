-- AF G2 (OPEN_ITEMS N48 (4), D-AF-32, AF-24): "một bảng giá mặc định mỗi workspace" trở thành ràng buộc DB.
--
-- Hệ cũ chỉ giữ luật này bằng `updateMany({isDefault: true} -> false)` rồi ghi hàng mới trong cùng transaction; hai lượt TẠO
-- `isDefault = true` song song (READ COMMITTED — lượt sau không thấy hàng chưa commit của lượt trước) cho ra HAI default, và
-- V1 chỉ có btree thường (`PricingRule_workspaceId_isDefault_idx`). Partial unique index là backstop: bên thua nhận 23505 ⇒
-- 1351 PRICING_RULE_DEFAULT_CONFLICT, tải lại rồi thử lại. Đường ghi vẫn tự bỏ cờ default cũ trước (PricingRuleServiceImpl),
-- index chỉ bắt cuộc đua.
--
-- Đã đo Neon 2026-09-14 (G1.3): 0 workspace có >1 default (2 hàng PricingRule, 0 default) ⇒ import dữ liệu thật qua được.
-- Chạy lại G1.3 trên production NGAY TRƯỚC cutover — production còn ghi tới ngày đó (NEON_DATA_MIGRATION_RUNBOOK preflight).
CREATE UNIQUE INDEX "PricingRule_workspaceId_default_key"
    ON "PricingRule" ("workspaceId")
    WHERE "isDefault";
