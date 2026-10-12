-- Status automation v2, W5-A (spec section 11 row "Video xu ly loi", AC20): when a cut fails processing, its uploader is
-- told to upload again. Until now that notice reused VIDEO_VERSION_UPLOADED (the "ready" type), so the bell showed a
-- failure with the success icon and the FE could not tell the two apart. Its own type from here on.
--
-- Not used in this migration, so adding the enum value inside Flyway's transaction is allowed (PostgreSQL 12+).
ALTER TYPE public."NotificationType" ADD VALUE IF NOT EXISTS 'VIDEO_VERSION_FAILED';
