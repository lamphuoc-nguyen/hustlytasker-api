-- Velox HQ (VX-D23): "Notify team" on an HQ item. DDL-only, its own migration — Postgres won't use a value added
-- by ALTER TYPE ... ADD VALUE in the same transaction (the V5/V18 pattern).
ALTER TYPE public."NotificationType" ADD VALUE 'HQ_ITEM_UPDATED';
