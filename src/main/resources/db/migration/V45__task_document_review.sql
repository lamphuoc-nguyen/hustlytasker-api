-- Velox "Document review · anchored comment" (VX-E04): a Document task (script, brief) is reviewed like a cut.
--
-- TaskDocumentRevision — "Version 2": the document's text frozen at a point in time, so a reviewer's notes keep
-- meaning what they meant even while the writer keeps editing. Numbered per task from 1.
CREATE TABLE "TaskDocumentRevision" (
    id            text PRIMARY KEY,
    "workspaceId" text      NOT NULL REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "taskId"      text      NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    number        integer   NOT NULL,
    html          text,
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "TaskDocumentRevision_taskId_number_key" UNIQUE ("taskId", number)
);

-- TaskDocumentComment — a note on the text, anchored to WHAT it quotes rather than where ("the second paragraph"
-- stops being true when someone adds a paragraph). The anchor is a text-quote selector: the quoted text, a little of
-- the text either side to tell repeats apart, and its offset as a tie-breaker, plus the version on screen.
--   COMMENT    — a remark; resolved / reopened.
--   SUGGESTION — a proposed replacement for the quote; ACCEPTED or REJECTED only by someone who may edit the text.
-- Replies (parentId) are plain comments without an anchor, one level deep.
CREATE TABLE "TaskDocumentComment" (
    id             text PRIMARY KEY,
    "workspaceId"  text      NOT NULL REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "taskId"       text      NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    "parentId"     text REFERENCES "TaskDocumentComment" (id) ON DELETE CASCADE,
    kind           text      NOT NULL DEFAULT 'COMMENT'
        CONSTRAINT "TaskDocumentComment_kind_check" CHECK (kind IN ('COMMENT', 'SUGGESTION')),
    -- The version on screen when it was written; 0 = before the first version.
    revision       integer   NOT NULL DEFAULT 0,
    quote          text,
    "quotePrefix"  text,
    "quoteSuffix"  text,
    "quoteStart"   integer,
    suggestion     text,
    body           text      NOT NULL DEFAULT '',
    status         text      NOT NULL DEFAULT 'OPEN'
        CONSTRAINT "TaskDocumentComment_status_check" CHECK (status IN ('OPEN', 'RESOLVED', 'ACCEPTED', 'REJECTED')),
    "authorId"     text,
    "resolvedById" text,
    "resolvedAt"   timestamp,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX "TaskDocumentComment_taskId_idx" ON "TaskDocumentComment" ("taskId");
