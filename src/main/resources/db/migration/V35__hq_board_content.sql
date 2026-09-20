-- Velox HQ board (VX-D22): a board's stages and the items on them. Deliberately NOT the task pipeline: an internal
-- process ("To do / In progress / Done", or whatever a team names it) is free-form, so stages are rows a board owns,
-- with no status vocabulary and no state machine behind them.

CREATE TABLE "HqStage" (
    id          text PRIMARY KEY,
    "profileId" text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "boardId"   text      NOT NULL REFERENCES "HqBoard" (id) ON DELETE CASCADE,
    name        text      NOT NULL,
    "sortOrder" integer   NOT NULL DEFAULT 0,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "HqStage_boardId_idx" ON "HqStage" ("boardId");

CREATE TABLE "HqItem" (
    id            text PRIMARY KEY,
    "profileId"   text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "boardId"     text      NOT NULL REFERENCES "HqBoard" (id) ON DELETE CASCADE,
    -- An item always sits on a stage; deleting a stage moves its items first (the service refuses the last stage).
    "stageId"     text      NOT NULL REFERENCES "HqStage" (id) ON DELETE CASCADE,
    title         text      NOT NULL,
    notes         text,
    -- A teammate on the hook for it. No FK to "User": the same loose coupling the rest of the app uses across modules.
    "assigneeId"  text,
    "sortOrder"   integer   NOT NULL DEFAULT 0,
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "HqItem_boardId_idx" ON "HqItem" ("boardId");
CREATE INDEX "HqItem_stageId_idx" ON "HqItem" ("stageId");
