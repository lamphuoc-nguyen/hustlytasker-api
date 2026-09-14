-- The system admin a session was issued to while impersonating "userId"; NULL for ordinary sessions.
-- Refresh copies it onto the rotated session and back into the access token. Before this column the claim lived
-- only in the 15-minute access token, so the first refresh silently turned an impersonation into a plain session
-- as the target user (no marker, revert refused, the password-change block gone).
-- No FK to "User": a session row must not block deleting the admin's account.
ALTER TABLE "Session"
    ADD COLUMN "impersonatorId" text;
