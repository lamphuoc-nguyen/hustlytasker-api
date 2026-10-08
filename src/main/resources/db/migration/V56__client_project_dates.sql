-- VX-NAV-TIMELINE: a project's own start and end dates.
--
-- Until now the only period a project had was the workspace it sits in, and a workspace is one month's books
-- (rollover opens the next one) — so a campaign that runs across a month boundary, or only a week of one, had
-- nowhere to say so. Both NULL (the default, and what every existing row gets) means "automatic": the project
-- is described by the deadlines of its own tasks, which is what the progress endpoint now reports.
--
-- Dates, not timestamps: a project runs on days, and a timestamp would drag the agency's timezone into a field
-- nobody enters a time into.
ALTER TABLE "Client"
    ADD COLUMN "startDate" date,
    ADD COLUMN "endDate"   date;
