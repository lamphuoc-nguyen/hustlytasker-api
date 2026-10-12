-- Voice notes on review comments (Timeliner's mic): an attachment may now be a recording as well as an image. The
-- service canonicalizes the mime type before saving (ReviewMediaTypes.canonicalAudioMime), so the allowlist here is
-- exactly the canonical forms — anything else still can't be stored.
ALTER TABLE "CommentAttachment" DROP CONSTRAINT attachment_image_only;

ALTER TABLE "CommentAttachment" ADD CONSTRAINT attachment_image_or_voice CHECK (
    "mimeType" LIKE 'image/%'
    OR "mimeType" IN ('audio/webm', 'audio/ogg', 'audio/mp4', 'audio/mpeg', 'audio/wav')
);
