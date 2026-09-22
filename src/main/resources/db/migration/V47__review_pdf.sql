-- Velox "PDF review · page annotation" (VX-E07): a PDF (brief, storyboard, script export) is reviewed like an image —
-- uploaded as a version of an output, ready as soon as it is stored (no transcoding), and commented on page by page.
-- A new value of the native enum is only added here, never used in the same migration.
ALTER TYPE "ReviewMediaKind" ADD VALUE IF NOT EXISTS 'PDF';

-- The page a comment (and its drawing) is on, counted from 1 — the PDF's own page numbering. Only on PDF versions; a
-- video comment keeps its timecode instead. The drawing's coordinates are relative to that page, so it lands on the same
-- spot at any zoom.
ALTER TABLE "ReviewComment"
    ADD COLUMN "pageNumber" integer CONSTRAINT "ReviewComment_pageNumber_check" CHECK ("pageNumber" >= 1);
