-- Migration for P1 Availability feature

CREATE TYPE public."ScheduleExceptionType" AS ENUM ('BLOCK', 'ADD');

CREATE TABLE public."ScheduleRule" (
    "id" text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "dayOfWeek" integer NOT NULL,
    "startTime" text NOT NULL,
    "endTime" text NOT NULL,
    "timezone" text NOT NULL,
    "isActive" boolean DEFAULT true NOT NULL,
    "updatedById" text NOT NULL,
    "version" integer DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    CONSTRAINT "ScheduleRule_pkey" PRIMARY KEY ("id")
);

CREATE TABLE public."ScheduleException" (
    "id" text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "date" timestamp(3) without time zone NOT NULL,
    "startTime" text NOT NULL,
    "endTime" text NOT NULL,
    "type" public."ScheduleExceptionType" NOT NULL,
    "reason" text,
    "updatedById" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    CONSTRAINT "ScheduleException_pkey" PRIMARY KEY ("id")
);

CREATE TABLE public."DailyAvailability" (
    "id" text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "date" timestamp(3) without time zone NOT NULL,
    "schedule24slot" jsonb NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    CONSTRAINT "DailyAvailability_pkey" PRIMARY KEY ("id")
);

-- Foreign keys
ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"("id") ON UPDATE CASCADE ON DELETE CASCADE;
ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"("id") ON UPDATE CASCADE ON DELETE CASCADE;
ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"("id") ON UPDATE CASCADE ON DELETE CASCADE;

ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"("id") ON UPDATE CASCADE ON DELETE CASCADE;
ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"("id") ON UPDATE CASCADE ON DELETE CASCADE;
ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"("id") ON UPDATE CASCADE ON DELETE CASCADE;

ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"("id") ON UPDATE CASCADE ON DELETE CASCADE;
ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"("id") ON UPDATE CASCADE ON DELETE CASCADE;
ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"("id") ON UPDATE CASCADE ON DELETE CASCADE;

-- Indexes for efficient querying
CREATE INDEX "idx_ScheduleRule_workspaceId" ON public."ScheduleRule" USING btree ("workspaceId");
CREATE INDEX "idx_ScheduleRule_userId" ON public."ScheduleRule" USING btree ("userId");

CREATE INDEX "idx_ScheduleException_workspaceId" ON public."ScheduleException" USING btree ("workspaceId");
CREATE INDEX "idx_ScheduleException_userId" ON public."ScheduleException" USING btree ("userId");
CREATE INDEX "idx_ScheduleException_date" ON public."ScheduleException" USING btree ("date");

CREATE INDEX "idx_DailyAvailability_workspaceId" ON public."DailyAvailability" USING btree ("workspaceId");
CREATE INDEX "idx_DailyAvailability_userId" ON public."DailyAvailability" USING btree ("userId");
CREATE INDEX "idx_DailyAvailability_date" ON public."DailyAvailability" USING btree ("date");
