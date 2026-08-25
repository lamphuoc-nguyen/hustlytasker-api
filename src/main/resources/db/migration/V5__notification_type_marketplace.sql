-- F05 A10: marketplace claim/return get their own NotificationType values instead of reusing
-- TASK_ASSIGNED/TASK_UNASSIGNED, so a future notification UI can tell "claimed from marketplace"
-- apart from "assigned by admin" without inspecting claimSource.
-- DDL only, no other statement in this file may reference the new values in the same transaction
-- (Postgres forbids using an ALTER TYPE ... ADD VALUE in the transaction that added it).
ALTER TYPE public."NotificationType" ADD VALUE 'TASK_CLAIMED';
ALTER TYPE public."NotificationType" ADD VALUE 'TASK_RETURNED';
