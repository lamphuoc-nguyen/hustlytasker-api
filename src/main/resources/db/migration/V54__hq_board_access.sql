-- VX-R14 — who may open one HQ board. Until now every board was the whole team's: HQ itself is team-only
-- (ProfileRole USER+), and inside it nothing was narrower. A handbook is fine like that; a board about pay,
-- hiring or a client problem is not.
--
-- ONE rule, on purpose. 'TEAM' is what every existing board keeps (the DEFAULT below is the old behaviour,
-- so this migration changes nothing for anybody). 'MEMBERS' means: the people listed in "HqBoardMember",
-- plus the agency's admins and the board's creator, who administer it and are never locked out of it.
--
-- There is deliberately NO deny list. An allow list with exceptions layered on top is the thing nobody can
-- predict the outcome of, and a permission nobody can predict is not a permission anyone should trust.
ALTER TABLE "HqBoard"
    ADD COLUMN "visibility" text NOT NULL DEFAULT 'TEAM'
        CONSTRAINT "HqBoard_visibility_check" CHECK ("visibility" IN ('TEAM', 'MEMBERS'));

CREATE TABLE "HqBoardMember" (
    id          text PRIMARY KEY,
    "profileId" text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "boardId"   text      NOT NULL REFERENCES "HqBoard" (id) ON DELETE CASCADE,
    -- No FK to "User": a person removed from the agency simply stops matching the team check, and the row
    -- going stale is harmless. Same reasoning as HqItem.assigneeId.
    "userId"    text      NOT NULL,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- One row per person per board — the list is a set, and saving it twice must not double it.
CREATE UNIQUE INDEX "HqBoardMember_boardId_userId_key" ON "HqBoardMember" ("boardId", "userId");
-- "Which boards may this person open" — the board list asks it once per page load.
CREATE INDEX "HqBoardMember_profileId_userId_idx" ON "HqBoardMember" ("profileId", "userId");
