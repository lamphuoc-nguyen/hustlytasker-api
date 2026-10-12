-- Status automation v2, W3 fix (spec section 9.4, R5): who wrote the task's delivery link (Task."productLink").
--
-- The send to the client fills the delivery link "only when it is empty or an old review link — never over a link a
-- MANAGER typed". The same column also carries the editor's own "submit by link" (guided Submit, the In progress ->
-- Revision delivery), which is an internal submission: the send must replace it with the review link, and the client
-- portal must not show it. Nothing in the row told the two apart.
--
--   MANAGER      an admin/owner typed it — the send keeps it
--   EDITOR       the task's editor submitted it — the send replaces it, the portal hides it until then
--   REVIEW_LINK  the send wrote the task's /r/<slug> review link
--   NULL         rows from before this migration: read as "not typed by a manager" — the send replaces it, exactly as
--                every send did before W3 (no backfill: nothing records who typed an existing link)
ALTER TABLE "Task"
    ADD COLUMN "productLinkSource" text
        CONSTRAINT "Task_productLinkSource_check" CHECK ("productLinkSource" IN ('MANAGER', 'EDITOR', 'REVIEW_LINK'));
