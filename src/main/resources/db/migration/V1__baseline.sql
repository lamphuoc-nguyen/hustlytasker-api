--
-- PostgreSQL database dump
--


-- Dumped from database version 17.10 (4f20678)
-- Dumped by pg_dump version 18.4

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET transaction_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: neon_auth; Type: SCHEMA; Schema: -; Owner: -
--

CREATE SCHEMA neon_auth;


--
-- Name: pgrst; Type: SCHEMA; Schema: -; Owner: -
--

CREATE SCHEMA pgrst;


--
-- Name: public; Type: SCHEMA; Schema: -; Owner: -
--

-- *not* creating schema, since initdb creates it


--
-- Name: SCHEMA public; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON SCHEMA public IS '';


--
-- Name: ClaimSource; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ClaimSource" AS ENUM (
    'ADMIN',
    'MARKET'
);


--
-- Name: ClientRequestStatus; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ClientRequestStatus" AS ENUM (
    'NEW',
    'REVIEWING',
    'ACCEPTED',
    'REJECTED'
);


--
-- Name: ClientTier; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ClientTier" AS ENUM (
    'DIAMOND',
    'GOLD',
    'SILVER',
    'WARNING',
    'standard'
);


--
-- Name: CommentVisibility; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."CommentVisibility" AS ENUM (
    'INTERNAL',
    'CLIENT'
);


--
-- Name: ContactStatus; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ContactStatus" AS ENUM (
    'PENDING',
    'ACCEPTED',
    'DECLINED',
    'BLOCKED'
);


--
-- Name: InvoiceStatus; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."InvoiceStatus" AS ENUM (
    'DRAFT',
    'SENT',
    'PAID',
    'OVERDUE',
    'VOID'
);


--
-- Name: InvoiceTaskStatus; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."InvoiceTaskStatus" AS ENUM (
    'UNBILLED',
    'INVOICED'
);


--
-- Name: NotificationType; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."NotificationType" AS ENUM (
    'TASK_ASSIGNED',
    'TASK_UNASSIGNED',
    'TASK_STATUS_CHANGED',
    'TASK_DEADLINE_APPROACHING',
    'TASK_OVERDUE',
    'TASK_COMMENT',
    'TASK_STARTED',
    'TASK_DELIVERED',
    'WORKSPACE_INVITATION_ACCEPTED',
    'WORKSPACE_INVITATION_DECLINED',
    'WORKSPACE_INVITATION_RECEIVED',
    'VIDEO_VERSION_UPLOADED',
    'VIDEO_COMMENT_NEW',
    'VIDEO_REVIEW_APPROVED',
    'VIDEO_CHANGES_REQUESTED',
    'TASK_CLIENT_SUBMITTED',
    'COMMENT_ASSIGNED',
    'COMMENT_RESOLVED'
);


--
-- Name: ProfileRole; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ProfileRole" AS ENUM (
    'OWNER',
    'ADMIN',
    'USER',
    'CLIENT'
);


--
-- Name: RawFootageDisplayType; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."RawFootageDisplayType" AS ENUM (
    'PER_LINK',
    'BATCH',
    'MULTI_HOOK_MAP'
);


--
-- Name: ReviewMediaKind; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ReviewMediaKind" AS ENUM (
    'IMAGE',
    'VIDEO'
);


--
-- Name: ReviewPipelineStatus; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ReviewPipelineStatus" AS ENUM (
    'UPLOADING',
    'UPLOADED',
    'PROCESSING',
    'READY',
    'FAILED'
);


--
-- Name: ReviewState; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ReviewState" AS ENUM (
    'DRAFT',
    'AWAITING_REVIEW',
    'CHANGES_REQUESTED',
    'APPROVED'
);


--
-- Name: ScheduleExceptionType; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."ScheduleExceptionType" AS ENUM (
    'BLOCK',
    'ADD'
);


--
-- Name: UserRole; Type: TYPE; Schema: public; Owner: -
--

CREATE TYPE public."UserRole" AS ENUM (
    'ADMIN',
    'USER',
    'AGENCY_ADMIN',
    'LOCKED',
    'CLIENT'
);


--
-- Name: pre_config(); Type: FUNCTION; Schema: pgrst; Owner: -
--

CREATE FUNCTION pgrst.pre_config() RETURNS void
    LANGUAGE sql
    AS $$
  SELECT
      set_config('pgrst.db_schemas', 'public', true)
    , set_config('pgrst.db_aggregates_enabled', 'true', true)
    , set_config('pgrst.db_anon_role', 'anonymous', true)
    , set_config('pgrst.jwt_role_claim_key', '.role', true)
$$;


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: account; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.account (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    "accountId" text NOT NULL,
    "providerId" text NOT NULL,
    "userId" uuid NOT NULL,
    "accessToken" text,
    "refreshToken" text,
    "idToken" text,
    "accessTokenExpiresAt" timestamp with time zone,
    "refreshTokenExpiresAt" timestamp with time zone,
    scope text,
    password text,
    "createdAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp with time zone NOT NULL
);


--
-- Name: invitation; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.invitation (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    "organizationId" uuid NOT NULL,
    email text NOT NULL,
    role text,
    status text NOT NULL,
    "expiresAt" timestamp with time zone NOT NULL,
    "createdAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "inviterId" uuid NOT NULL
);


--
-- Name: jwks; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.jwks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    "publicKey" text NOT NULL,
    "privateKey" text NOT NULL,
    "createdAt" timestamp with time zone NOT NULL,
    "expiresAt" timestamp with time zone
);


--
-- Name: member; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.member (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    "organizationId" uuid NOT NULL,
    "userId" uuid NOT NULL,
    role text NOT NULL,
    "createdAt" timestamp with time zone NOT NULL
);


--
-- Name: organization; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.organization (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name text NOT NULL,
    slug text NOT NULL,
    logo text,
    "createdAt" timestamp with time zone NOT NULL,
    metadata text
);


--
-- Name: project_config; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.project_config (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name text NOT NULL,
    endpoint_id text NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    trusted_origins jsonb NOT NULL,
    social_providers jsonb NOT NULL,
    email_provider jsonb,
    email_and_password jsonb,
    allow_localhost boolean NOT NULL,
    plugin_configs jsonb,
    webhook_config jsonb
);


--
-- Name: session; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.session (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    "expiresAt" timestamp with time zone NOT NULL,
    token text NOT NULL,
    "createdAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp with time zone NOT NULL,
    "ipAddress" text,
    "userAgent" text,
    "userId" uuid NOT NULL,
    "impersonatedBy" text,
    "activeOrganizationId" text
);


--
-- Name: user; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth."user" (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name text NOT NULL,
    email text NOT NULL,
    "emailVerified" boolean NOT NULL,
    image text,
    "createdAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    role text,
    banned boolean,
    "banReason" text,
    "banExpires" timestamp with time zone
);


--
-- Name: verification; Type: TABLE; Schema: neon_auth; Owner: -
--

CREATE TABLE neon_auth.verification (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    identifier text NOT NULL,
    value text NOT NULL,
    "expiresAt" timestamp with time zone NOT NULL,
    "createdAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: Agency; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Agency" (
    id text NOT NULL,
    name text NOT NULL,
    code text NOT NULL,
    "ownerId" text,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "profileId" text
);


--
-- Name: Attachment; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Attachment" (
    id text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "wikiPageId" text,
    url text NOT NULL,
    "fileName" text NOT NULL,
    "mimeType" text NOT NULL,
    "sizeBytes" integer NOT NULL,
    width integer,
    height integer,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: AuditLog; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."AuditLog" (
    id bigint NOT NULL,
    "workspaceId" text,
    "actorUserId" text,
    action text NOT NULL,
    "targetType" text NOT NULL,
    "targetId" text,
    "beforeData" jsonb,
    "afterData" jsonb,
    "ipAddress" text,
    "userAgent" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "userId" text
);


--
-- Name: AuditLog_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public."AuditLog_id_seq"
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: AuditLog_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public."AuditLog_id_seq" OWNED BY public."AuditLog".id;


--
-- Name: BillingProfile; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."BillingProfile" (
    id text NOT NULL,
    "profileName" text NOT NULL,
    "beneficiaryName" text NOT NULL,
    "bankName" text NOT NULL,
    "accountNumber" text NOT NULL,
    "swiftCode" text,
    address text,
    "isDefault" boolean DEFAULT false NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    notes text,
    "profileId" text,
    currency text DEFAULT '$'::text
);


--
-- Name: BonusConfig; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."BonusConfig" (
    id text NOT NULL,
    "profileId" text NOT NULL,
    "top1Enabled" boolean DEFAULT true NOT NULL,
    "top1Percent" numeric(65,30) DEFAULT 0 NOT NULL,
    "top2Enabled" boolean DEFAULT false NOT NULL,
    "top2Percent" numeric(65,30) DEFAULT 0 NOT NULL,
    "top3Enabled" boolean DEFAULT false NOT NULL,
    "top3Percent" numeric(65,30) DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Client; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Client" (
    id integer NOT NULL,
    name text NOT NULL,
    "parentId" integer,
    "aiScore" numeric(65,30) DEFAULT 0 NOT NULL,
    "frictionIndex" numeric(65,30) DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "inputQuality" integer DEFAULT 3 NOT NULL,
    "paymentRating" integer DEFAULT 3 NOT NULL,
    tier public."ClientTier" DEFAULT 'standard'::public."ClientTier" NOT NULL,
    "depositBalance" numeric(65,30) DEFAULT 0 NOT NULL,
    "workspaceId" text,
    "profileId" text,
    "deletedAt" timestamp(3) without time zone,
    "hardDeleteAfter" timestamp(3) without time zone,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    "mergedIntoId" integer
);


--
-- Name: ClientShareLink; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ClientShareLink" (
    id text NOT NULL,
    "tokenHash" text NOT NULL,
    "clientId" integer NOT NULL,
    "profileId" text NOT NULL,
    "createdById" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "revokedAt" timestamp(3) without time zone,
    "expiresAt" timestamp(3) without time zone,
    "lastAccessedAt" timestamp(3) without time zone,
    "accessCount" integer DEFAULT 0 NOT NULL,
    "allowDownload" boolean DEFAULT false NOT NULL,
    "allowVideoComments" boolean DEFAULT true NOT NULL,
    "canApprove" boolean DEFAULT true NOT NULL,
    "passphraseHash" text,
    "showAllVersions" boolean DEFAULT true NOT NULL,
    "notifyEmail" text,
    "notifyEmailCodeExpiresAt" timestamp(3) without time zone,
    "notifyEmailCodeHash" text,
    "notifyEmailPending" text,
    "notifyEmailUnsubToken" text,
    "notifyEmailVerifiedAt" timestamp(3) without time zone
);


--
-- Name: ClientTaskRequest; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ClientTaskRequest" (
    id text NOT NULL,
    "profileId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "clientId" integer,
    "viaShareLinkId" text,
    "submittedVia" text DEFAULT 'SHARE_LINK'::text NOT NULL,
    title text NOT NULL,
    "videoList" text,
    "desiredType" text,
    "desiredDeadline" timestamp(3) without time zone,
    "rawFootage" text,
    "collectFile" text,
    "bRoll" text,
    refs text,
    "submitFolder" text,
    script text,
    notes text,
    status public."ClientRequestStatus" DEFAULT 'NEW'::public."ClientRequestStatus" NOT NULL,
    "reviewedById" text,
    "reviewedAt" timestamp(3) without time zone,
    "rejectionNote" text,
    "taskId" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Client_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public."Client_id_seq"
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: Client_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public."Client_id_seq" OWNED BY public."Client".id;


--
-- Name: CommentAttachment; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."CommentAttachment" (
    id text NOT NULL,
    "commentId" text NOT NULL,
    "r2Key" text NOT NULL,
    "fileName" text NOT NULL,
    "mimeType" text NOT NULL,
    "sizeBytes" bigint NOT NULL,
    width integer,
    height integer,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT attachment_image_only CHECK (("mimeType" ~~ 'image/%'::text))
);


--
-- Name: CommentReaction; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."CommentReaction" (
    id text NOT NULL,
    "commentId" text NOT NULL,
    emoji text NOT NULL,
    "userId" text,
    "guestSessionId" text,
    "reactorKey" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT reaction_actor_xor CHECK ((("userId" IS NULL) <> ("guestSessionId" IS NULL)))
);


--
-- Name: Contact; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Contact" (
    id text NOT NULL,
    "requesterId" text NOT NULL,
    "receiverId" text NOT NULL,
    status public."ContactStatus" DEFAULT 'PENDING'::public."ContactStatus" NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: DailyAvailability; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."DailyAvailability" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    date timestamp(3) without time zone NOT NULL,
    schedule jsonb NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: EmailVerificationToken; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."EmailVerificationToken" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "tokenHash" text NOT NULL,
    email text NOT NULL,
    "expiresAt" timestamp(3) without time zone NOT NULL,
    "usedAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    purpose text DEFAULT 'EMAIL_VERIFICATION'::text NOT NULL
);


--
-- Name: ErrorDictionary; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ErrorDictionary" (
    id text NOT NULL,
    code text NOT NULL,
    description text NOT NULL,
    severity integer DEFAULT 3 NOT NULL,
    penalty integer DEFAULT 1 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "isActive" boolean DEFAULT true NOT NULL
);


--
-- Name: ErrorLog; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ErrorLog" (
    id text NOT NULL,
    "taskId" text NOT NULL,
    "userId" text NOT NULL,
    "errorId" text NOT NULL,
    frequency integer DEFAULT 1 NOT NULL,
    "calculatedScore" integer NOT NULL,
    "detectedById" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text
);


--
-- Name: Event; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Event" (
    id text NOT NULL,
    "sessionId" text NOT NULL,
    "userId" text,
    "eventType" text NOT NULL,
    "featureName" text NOT NULL,
    metadata jsonb,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: GuestEmailVerification; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."GuestEmailVerification" (
    id text NOT NULL,
    email text NOT NULL,
    "codeHash" text NOT NULL,
    "shareLinkId" text NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    "expiresAt" timestamp(3) without time zone NOT NULL,
    "consumedAt" timestamp(3) without time zone,
    "requestIp" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: GuestSession; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."GuestSession" (
    id text NOT NULL,
    "shareLinkId" text NOT NULL,
    "tokenHash" text NOT NULL,
    name text NOT NULL,
    email text NOT NULL,
    "userAgent" text,
    "firstSeenAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "lastSeenAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "emailVerifiedAt" timestamp(3) without time zone
);


--
-- Name: GuestSubscription; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."GuestSubscription" (
    id text NOT NULL,
    email text NOT NULL,
    "assetId" text NOT NULL,
    "shareLinkId" text NOT NULL,
    "guestSessionId" text,
    "verifiedAt" timestamp(3) without time zone NOT NULL,
    "verifyIp" text,
    "unsubscribedAt" timestamp(3) without time zone,
    "unsubscribeToken" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: IntegrationToken; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."IntegrationToken" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    provider text NOT NULL,
    "accessToken" text NOT NULL,
    "refreshToken" text,
    "expiresAt" timestamp(3) without time zone,
    "accountEmail" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Invoice; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Invoice" (
    id text NOT NULL,
    "invoiceNumber" text NOT NULL,
    "clientId" integer NOT NULL,
    "createdBy" text NOT NULL,
    "issueDate" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "dueDate" timestamp(3) without time zone,
    "subtotalAmount" numeric(65,30) DEFAULT 0 NOT NULL,
    "depositDeducted" numeric(65,30) DEFAULT 0 NOT NULL,
    "taxPercent" numeric(65,30) DEFAULT 0 NOT NULL,
    "taxAmount" numeric(65,30) DEFAULT 0 NOT NULL,
    "totalDue" numeric(65,30) DEFAULT 0 NOT NULL,
    status public."InvoiceStatus" DEFAULT 'DRAFT'::public."InvoiceStatus" NOT NULL,
    "filePath" text,
    "fileCreatedAt" timestamp(3) without time zone,
    "billingSnapshot" jsonb NOT NULL,
    "clientSnapshot" jsonb,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "workspaceId" text,
    "clientUserId" text,
    "profileId" text,
    "clientDepositDeducted" numeric(65,30)
);


--
-- Name: InvoiceItem; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."InvoiceItem" (
    id text NOT NULL,
    "invoiceId" text NOT NULL,
    "taskId" text,
    description text NOT NULL,
    quantity integer DEFAULT 1 NOT NULL,
    "unitPrice" numeric(65,30) DEFAULT 0 NOT NULL,
    amount numeric(65,30) DEFAULT 0 NOT NULL
);


--
-- Name: LoginAttempt; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."LoginAttempt" (
    id text NOT NULL,
    "userId" text,
    "emailTried" text NOT NULL,
    success boolean NOT NULL,
    "failReason" text,
    "ipAddress" text NOT NULL,
    "userAgent" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: MonthlyBonus; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."MonthlyBonus" (
    id text NOT NULL,
    "userId" text NOT NULL,
    month integer NOT NULL,
    year integer NOT NULL,
    rank integer NOT NULL,
    revenue numeric(65,30) NOT NULL,
    "executionTimeHours" double precision NOT NULL,
    "bonusAmount" numeric(65,30) NOT NULL,
    "calculatedAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text,
    "bonusPercent" numeric(65,30) DEFAULT 0
);


--
-- Name: MonthlyRank; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."MonthlyRank" (
    id text NOT NULL,
    "userId" text NOT NULL,
    month integer NOT NULL,
    year integer NOT NULL,
    "workspaceId" text NOT NULL,
    "totalTasks" integer DEFAULT 0 NOT NULL,
    "totalPenalty" integer DEFAULT 0 NOT NULL,
    "errorRate" double precision DEFAULT 0 NOT NULL,
    rank text DEFAULT 'UNRANKED'::text NOT NULL,
    "isLocked" boolean DEFAULT false NOT NULL,
    "payrollLockId" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "profileId" text
);


--
-- Name: Notification; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Notification" (
    id text NOT NULL,
    "userId" text NOT NULL,
    type public."NotificationType" NOT NULL,
    title text NOT NULL,
    body text NOT NULL,
    "avatarUrl" text,
    "isRead" boolean DEFAULT false NOT NULL,
    "isArchived" boolean DEFAULT false NOT NULL,
    "taskId" text,
    "actorId" text,
    metadata jsonb,
    "pushSentAt" timestamp(3) without time zone,
    "emailSentAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: NotificationPreference; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."NotificationPreference" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "emailEnabled" boolean DEFAULT true NOT NULL,
    "emailDigestMode" text DEFAULT 'REALTIME'::text NOT NULL,
    "quietHoursStart" integer,
    "quietHoursEnd" integer,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: PasswordResetOTP; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."PasswordResetOTP" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "otpHash" text NOT NULL,
    email text NOT NULL,
    "expiresAt" timestamp(3) without time zone NOT NULL,
    "attemptCount" integer DEFAULT 0 NOT NULL,
    "consumedAt" timestamp(3) without time zone,
    "invalidatedAt" timestamp(3) without time zone,
    "ipAddress" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    purpose text DEFAULT 'PASSWORD_RESET'::text NOT NULL
);


--
-- Name: Payment; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Payment" (
    id text NOT NULL,
    "clientId" integer NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text,
    "invoiceId" text,
    amount numeric(65,30) DEFAULT 0 NOT NULL,
    "paidAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    method text,
    note text,
    "recordedById" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Payroll; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Payroll" (
    id text NOT NULL,
    "userId" text NOT NULL,
    month integer NOT NULL,
    year integer NOT NULL,
    "baseSalary" numeric(65,30) DEFAULT 0 NOT NULL,
    bonus numeric(65,30) DEFAULT 0 NOT NULL,
    "totalAmount" numeric(65,30) NOT NULL,
    status text DEFAULT 'UNPAID'::text NOT NULL,
    "paidAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text
);


--
-- Name: PayrollLock; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."PayrollLock" (
    id text NOT NULL,
    month integer NOT NULL,
    year integer NOT NULL,
    "isLocked" boolean DEFAULT false NOT NULL,
    "lockedAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "lockedBy" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text
);


--
-- Name: PerformanceMetric; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."PerformanceMetric" (
    id text NOT NULL,
    "userId" text NOT NULL,
    month integer NOT NULL,
    year integer NOT NULL,
    revenue numeric(65,30) DEFAULT 0 NOT NULL,
    "avgCompletionTime" integer DEFAULT 0 NOT NULL,
    "onTimeRate" double precision DEFAULT 100 NOT NULL,
    "internalRevisionCount" integer DEFAULT 0 NOT NULL,
    "clientRevisionCount" integer DEFAULT 0 NOT NULL,
    score double precision DEFAULT 0 NOT NULL,
    classification text DEFAULT 'NORMAL'::text NOT NULL,
    "measuredAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text
);


--
-- Name: PriceTemplate; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."PriceTemplate" (
    id text NOT NULL,
    name text NOT NULL,
    "priceUSD" double precision,
    "wageVND" double precision,
    "sortOrder" integer DEFAULT 0 NOT NULL,
    "workspaceId" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: PricingRule; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."PricingRule" (
    id text NOT NULL,
    name text NOT NULL,
    "clientId" integer,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "ruleType" text NOT NULL,
    config jsonb NOT NULL,
    "isDefault" boolean DEFAULT false NOT NULL,
    "sortOrder" integer DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Profile; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Profile" (
    id text NOT NULL,
    name text NOT NULL,
    "bannerUrl" text,
    "logoUrl" text,
    settings jsonb,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "deletedAt" timestamp(3) without time zone,
    "hardDeleteAfter" timestamp(3) without time zone,
    status text DEFAULT 'ACTIVE'::text NOT NULL
);


--
-- Name: ProfileAccess; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ProfileAccess" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "profileId" text NOT NULL,
    "grantedAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    role public."ProfileRole" DEFAULT 'USER'::public."ProfileRole" NOT NULL,
    "clientId" integer
);


--
-- Name: ProfileAccessRequest; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ProfileAccessRequest" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "targetProfileId" text NOT NULL,
    "requestedById" text NOT NULL,
    "approvedById" text,
    status text DEFAULT 'PENDING'::text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Project; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Project" (
    id integer NOT NULL,
    name text NOT NULL,
    code text,
    "clientId" integer NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "workspaceId" text,
    "clientUserId" text,
    "profileId" text
);


--
-- Name: Project_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public."Project_id_seq"
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: Project_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public."Project_id_seq" OWNED BY public."Project".id;


--
-- Name: PushSubscription; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."PushSubscription" (
    id text NOT NULL,
    "userId" text NOT NULL,
    endpoint text NOT NULL,
    p256dh text NOT NULL,
    auth text NOT NULL,
    "userAgent" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: RateLimitBucket; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."RateLimitBucket" (
    key text NOT NULL,
    "windowStart" timestamp(3) without time zone NOT NULL,
    count integer DEFAULT 0 NOT NULL
);


--
-- Name: Rating; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Rating" (
    id text NOT NULL,
    "taskId" text NOT NULL,
    "clientId" text,
    "staffId" text NOT NULL,
    "creativeQuality" numeric(65,30) NOT NULL,
    responsiveness numeric(65,30) NOT NULL,
    communication numeric(65,30) NOT NULL,
    "qualitativeFeedback" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "workspaceId" text,
    "ratedVia" text DEFAULT 'ACCOUNT'::text NOT NULL,
    "shareLinkId" text
);


--
-- Name: ReviewActivity; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ReviewActivity" (
    id text NOT NULL,
    type text NOT NULL,
    "workspaceId" text NOT NULL,
    "taskId" text,
    "folderId" text,
    "assetId" text,
    "versionId" text,
    "commentId" text,
    "shareLinkId" text,
    "actorUserId" text,
    "guestSessionId" text,
    "guestName" text,
    meta jsonb,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: ReviewAsset; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ReviewAsset" (
    id text NOT NULL,
    "folderId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "taskId" text,
    "clientId" text,
    name text NOT NULL,
    "mediaKind" public."ReviewMediaKind" NOT NULL,
    "statusId" text,
    "rowVersion" integer DEFAULT 0 NOT NULL,
    "currentVersionId" text,
    "createdById" text NOT NULL,
    "deletedAt" timestamp(3) without time zone,
    "deletedById" text,
    "deleteBatchId" text,
    "orphanedFromPurge" boolean DEFAULT false NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: ReviewComment; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ReviewComment" (
    id text NOT NULL,
    "versionId" text NOT NULL,
    "parentId" text,
    body text NOT NULL,
    "timecodeMs" integer,
    "durationMs" integer,
    annotation jsonb,
    "isInternal" boolean DEFAULT true NOT NULL,
    "authorId" text,
    "guestSessionId" text,
    "guestName" text,
    "shareLinkId" text,
    "resolvedAt" timestamp(3) without time zone,
    "resolvedById" text,
    "editedAt" timestamp(3) without time zone,
    "deletedAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    CONSTRAINT comment_author_xor CHECK ((("authorId" IS NULL) <> ("guestSessionId" IS NULL))),
    CONSTRAINT comment_range_needs_timecode CHECK ((("durationMs" IS NULL) OR ("timecodeMs" IS NOT NULL)))
);


--
-- Name: ReviewFolder; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ReviewFolder" (
    id text NOT NULL,
    "workspaceId" text NOT NULL,
    "parentId" text,
    name text NOT NULL,
    path text NOT NULL,
    depth integer NOT NULL,
    "systemKey" text,
    "clientId" text,
    "taskId" text,
    "itemCount" integer DEFAULT 0 NOT NULL,
    "totalSizeBytes" bigint DEFAULT 0 NOT NULL,
    "createdById" text,
    "deletedAt" timestamp(3) without time zone,
    "deletedById" text,
    "deleteBatchId" text,
    "orphanedFromPurge" boolean DEFAULT false NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "rowVersion" integer DEFAULT 0 NOT NULL
);


--
-- Name: ReviewVersion; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ReviewVersion" (
    id text NOT NULL,
    "assetId" text NOT NULL,
    "versionNumber" integer NOT NULL,
    "workspaceId" text NOT NULL,
    "fileName" text NOT NULL,
    "mediaKind" public."ReviewMediaKind" NOT NULL,
    "mimeType" text NOT NULL,
    "sizeBytes" bigint NOT NULL,
    "pipelineStatus" public."ReviewPipelineStatus" DEFAULT 'UPLOADING'::public."ReviewPipelineStatus" NOT NULL,
    "errorMessage" text,
    "uploadedAt" timestamp(3) without time zone,
    "readyAt" timestamp(3) without time zone,
    "durationMs" integer,
    "fpsNumerator" integer,
    "fpsDenominator" integer,
    width integer,
    height integer,
    "videoCodec" text,
    "audioCodec" text,
    "r2Key" text,
    "muxAssetId" text,
    "muxPlaybackId" text,
    "thumbTime" double precision,
    "thumbnailKey" text,
    "reviewState" public."ReviewState" DEFAULT 'DRAFT'::public."ReviewState" NOT NULL,
    "commentCount" integer DEFAULT 0 NOT NULL,
    "uploaderId" text NOT NULL,
    "deletedAt" timestamp(3) without time zone,
    "deletedById" text,
    "deleteBatchId" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: ScheduleException; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ScheduleException" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    date timestamp(3) without time zone NOT NULL,
    "startTime" text NOT NULL,
    "endTime" text NOT NULL,
    type public."ScheduleExceptionType" NOT NULL,
    reason text,
    timezone text DEFAULT 'Asia/Ho_Chi_Minh'::text NOT NULL,
    "updatedById" text,
    version integer DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: ScheduleRule; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ScheduleRule" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "dayOfWeek" integer NOT NULL,
    "startTime" text NOT NULL,
    "endTime" text NOT NULL,
    timezone text DEFAULT 'Asia/Ho_Chi_Minh'::text NOT NULL,
    "isActive" boolean DEFAULT true NOT NULL,
    "updatedById" text,
    version integer DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Session; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Session" (
    id text NOT NULL,
    "userId" text,
    "workspaceId" text,
    "ipAddress" text,
    "countryCode" text,
    city text,
    timezone text,
    "userAgent" text,
    "startTime" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "endTime" timestamp(3) without time zone,
    "durationSec" integer
);


--
-- Name: ShareLink; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ShareLink" (
    id text NOT NULL,
    slug text NOT NULL,
    "workspaceId" text NOT NULL,
    "taskId" text,
    name text,
    "rowVersion" integer DEFAULT 0 NOT NULL,
    "allowComments" boolean DEFAULT true NOT NULL,
    "allowDownload" boolean DEFAULT false NOT NULL,
    "downloadOnlyWhenApproved" boolean DEFAULT true NOT NULL,
    "showAllVersions" boolean DEFAULT false NOT NULL,
    "passwordHash" text,
    "expiresAt" timestamp(3) without time zone,
    "revokedAt" timestamp(3) without time zone,
    "viewCount" integer DEFAULT 0 NOT NULL,
    "lastViewedAt" timestamp(3) without time zone,
    "createdById" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: ShareLinkItem; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."ShareLinkItem" (
    id text NOT NULL,
    "shareLinkId" text NOT NULL,
    "folderId" text,
    "assetId" text,
    "sortIndex" integer DEFAULT 0 NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT share_item_scope_xor CHECK ((("folderId" IS NULL) <> ("assetId" IS NULL)))
);


--
-- Name: StudyPlaceProgress; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."StudyPlaceProgress" (
    id text NOT NULL,
    "workspaceId" text NOT NULL,
    "userId" text NOT NULL,
    "studySetId" text NOT NULL,
    "questionId" text NOT NULL,
    "easeFactor" double precision DEFAULT 2.5 NOT NULL,
    "intervalDays" integer DEFAULT 0 NOT NULL,
    repetition integer DEFAULT 0 NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    "correctAttempts" integer DEFAULT 0 NOT NULL,
    lapses integer DEFAULT 0 NOT NULL,
    "lastQuality" integer,
    bookmarked boolean DEFAULT false NOT NULL,
    "lastReviewedAt" timestamp(3) without time zone,
    "nextReviewAt" timestamp(3) without time zone,
    "masteredAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: TagCategory; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."TagCategory" (
    id text NOT NULL,
    name text NOT NULL,
    "profileId" text NOT NULL,
    "userId" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "workspaceId" text NOT NULL
);


--
-- Name: Task; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Task" (
    id text NOT NULL,
    title text NOT NULL,
    deadline timestamp(3) without time zone,
    value numeric(65,30) DEFAULT 0 NOT NULL,
    status text DEFAULT 'Đang thực hiện'::text NOT NULL,
    type text DEFAULT 'Short form'::text NOT NULL,
    "references" text,
    resources text,
    notes_vi text,
    "fileLink" text,
    "assigneeId" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "productLink" text,
    "isPenalized" boolean DEFAULT false NOT NULL,
    "exchangeRate" numeric(65,30) DEFAULT 25300,
    "jobPriceUSD" numeric(65,30) DEFAULT 0,
    "profitVND" numeric(65,30) DEFAULT 0,
    "wageVND" numeric(65,30) DEFAULT 0,
    "projectId" integer,
    "clientId" integer,
    "collectFilesLink" text,
    "assignedAgencyId" text,
    version integer DEFAULT 0 NOT NULL,
    "invoiceId" text,
    "invoiceStatus" public."InvoiceTaskStatus" DEFAULT 'UNBILLED'::public."InvoiceTaskStatus" NOT NULL,
    "isArchived" boolean DEFAULT false NOT NULL,
    "workspaceId" text,
    "clientUserId" text,
    "frameNote" text DEFAULT 'Thông tin tài khoản frame dành cho trường hợp bạn bị out ra khỏi frame của team'::text,
    "framePassword" text,
    "frameUsername" text,
    "submissionFolder" text,
    notes_en text,
    "profileId" text,
    "claimSource" public."ClaimSource" DEFAULT 'ADMIN'::public."ClaimSource" NOT NULL,
    "claimedAt" timestamp(3) without time zone,
    duration text,
    "assignedById" text,
    "clientFeedback" text,
    "clientReview" text,
    "clientReviewedAt" timestamp(3) without time zone,
    "currentVersionId" text
);


--
-- Name: TaskComment; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."TaskComment" (
    id text NOT NULL,
    "taskId" text NOT NULL,
    "authorType" text NOT NULL,
    "authorUserId" text,
    "viaShareLinkId" text,
    "clientId" integer,
    visibility public."CommentVisibility" DEFAULT 'CLIENT'::public."CommentVisibility" NOT NULL,
    body text NOT NULL,
    mentions text[],
    "editedAt" timestamp(3) without time zone,
    "isDeleted" boolean DEFAULT false NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "parentId" text,
    "actionAssignedAt" timestamp(3) without time zone,
    "actionAssignedById" text,
    "actionAssignedToId" text,
    "actionResolvedAt" timestamp(3) without time zone,
    "actionResolvedById" text,
    "pinnedAt" timestamp(3) without time zone,
    "pinnedById" text,
    "spawnedTaskId" text
);


--
-- Name: TaskCommentReaction; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."TaskCommentReaction" (
    id text NOT NULL,
    "commentId" text NOT NULL,
    emoji text NOT NULL,
    "userId" text,
    "viaShareLinkId" text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: TaskCommentReadState; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."TaskCommentReadState" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "taskId" text NOT NULL,
    "lastReadAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: TaskRawFootage; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."TaskRawFootage" (
    id text NOT NULL,
    "taskId" text NOT NULL,
    "displayType" public."RawFootageDisplayType" DEFAULT 'PER_LINK'::public."RawFootageDisplayType" NOT NULL,
    "veloxMap" jsonb,
    "sourceFolderUrl" text,
    "scannedAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "manualGraph" jsonb
);


--
-- Name: TaskTag; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."TaskTag" (
    id text NOT NULL,
    "taskId" text NOT NULL,
    "tagCategoryId" text NOT NULL
);


--
-- Name: UploadSession; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."UploadSession" (
    id text NOT NULL,
    "versionId" text NOT NULL,
    "idempotencyKey" text,
    "r2Key" text NOT NULL,
    "r2UploadId" text NOT NULL,
    "partSizeBytes" integer NOT NULL,
    "partsTotal" integer NOT NULL,
    "partsDone" integer DEFAULT 0 NOT NULL,
    "expiresAt" timestamp(3) without time zone NOT NULL,
    "completedAt" timestamp(3) without time zone,
    "abortedAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: User; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."User" (
    id text NOT NULL,
    username text NOT NULL,
    password text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "isTreasurer" boolean DEFAULT false NOT NULL,
    email text,
    nickname text,
    "phoneNumber" text,
    "paymentAccountNum" text,
    "paymentBankName" text,
    "paymentQrUrl" text,
    "agencyId" text,
    role public."UserRole" DEFAULT 'USER'::public."UserRole" NOT NULL,
    "profileId" text,
    "hasAcceptedTerms" boolean DEFAULT false NOT NULL,
    "termsAcceptedAt" timestamp(3) without time zone,
    "avatarUrl" text,
    "displayName" text,
    "emailVerified" boolean DEFAULT false NOT NULL,
    "emailVerifiedAt" timestamp(3) without time zone,
    "failedLoginAttempts" integer DEFAULT 0 NOT NULL,
    "hasCompletedEmailMigration" boolean DEFAULT false NOT NULL,
    "lastLoginAt" timestamp(3) without time zone,
    "lastLoginIp" text,
    "lastPasswordChangedAt" timestamp(3) without time zone,
    "lockedUntil" timestamp(3) without time zone,
    "sessionVersion" integer DEFAULT 0 NOT NULL,
    "allowExternalInvites" boolean DEFAULT true NOT NULL,
    "clientId" integer,
    "usernameSetByUser" boolean DEFAULT false NOT NULL,
    "authProvider" text DEFAULT 'email'::text,
    "googleId" text
);


--
-- Name: UserPresence; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."UserPresence" (
    "userId" text NOT NULL,
    status text DEFAULT 'OFFLINE'::text NOT NULL,
    "lastHeartbeat" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: WebhookEvent; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."WebhookEvent" (
    id text NOT NULL,
    provider text NOT NULL,
    type text NOT NULL,
    payload jsonb NOT NULL,
    "processedAt" timestamp(3) without time zone,
    "receivedAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: WikiPage; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."WikiPage" (
    id text NOT NULL,
    "workspaceId" text NOT NULL,
    "profileId" text NOT NULL,
    "parentId" text,
    title text NOT NULL,
    icon text,
    content text NOT NULL,
    "position" integer DEFAULT 0 NOT NULL,
    "authorId" text NOT NULL,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL
);


--
-- Name: Workspace; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."Workspace" (
    id text NOT NULL,
    name text NOT NULL,
    description text,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "profileId" text,
    "marketplaceOpen" boolean DEFAULT true NOT NULL,
    "deletedAt" timestamp(3) without time zone,
    "hardDeleteAfter" timestamp(3) without time zone,
    status text DEFAULT 'ACTIVE'::text NOT NULL
);


--
-- Name: WorkspaceInvitation; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."WorkspaceInvitation" (
    id text NOT NULL,
    "workspaceId" text NOT NULL,
    "invitedUserId" text,
    "invitedEmail" text,
    role text DEFAULT 'MEMBER'::text NOT NULL,
    token text NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    "invitedById" text NOT NULL,
    message text,
    "expiresAt" timestamp(3) without time zone NOT NULL,
    "respondedAt" timestamp(3) without time zone,
    "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt" timestamp(3) without time zone NOT NULL,
    "clientId" integer,
    "isClientInvite" boolean DEFAULT false NOT NULL
);


--
-- Name: WorkspaceMember; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public."WorkspaceMember" (
    id text NOT NULL,
    "userId" text NOT NULL,
    "workspaceId" text NOT NULL,
    role text DEFAULT 'MEMBER'::text NOT NULL,
    "joinedAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);


--
-- Name: AuditLog id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."AuditLog" ALTER COLUMN id SET DEFAULT nextval('public."AuditLog_id_seq"'::regclass);


--
-- Name: Client id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Client" ALTER COLUMN id SET DEFAULT nextval('public."Client_id_seq"'::regclass);


--
-- Name: Project id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Project" ALTER COLUMN id SET DEFAULT nextval('public."Project_id_seq"'::regclass);


--
-- Name: account account_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.account
    ADD CONSTRAINT account_pkey PRIMARY KEY (id);


--
-- Name: invitation invitation_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.invitation
    ADD CONSTRAINT invitation_pkey PRIMARY KEY (id);


--
-- Name: jwks jwks_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.jwks
    ADD CONSTRAINT jwks_pkey PRIMARY KEY (id);


--
-- Name: member member_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.member
    ADD CONSTRAINT member_pkey PRIMARY KEY (id);


--
-- Name: organization organization_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.organization
    ADD CONSTRAINT organization_pkey PRIMARY KEY (id);


--
-- Name: organization organization_slug_key; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.organization
    ADD CONSTRAINT organization_slug_key UNIQUE (slug);


--
-- Name: project_config project_config_endpoint_id_key; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.project_config
    ADD CONSTRAINT project_config_endpoint_id_key UNIQUE (endpoint_id);


--
-- Name: project_config project_config_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.project_config
    ADD CONSTRAINT project_config_pkey PRIMARY KEY (id);


--
-- Name: session session_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.session
    ADD CONSTRAINT session_pkey PRIMARY KEY (id);


--
-- Name: session session_token_key; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.session
    ADD CONSTRAINT session_token_key UNIQUE (token);


--
-- Name: user user_email_key; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth."user"
    ADD CONSTRAINT user_email_key UNIQUE (email);


--
-- Name: user user_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth."user"
    ADD CONSTRAINT user_pkey PRIMARY KEY (id);


--
-- Name: verification verification_pkey; Type: CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.verification
    ADD CONSTRAINT verification_pkey PRIMARY KEY (id);


--
-- Name: Agency Agency_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Agency"
    ADD CONSTRAINT "Agency_pkey" PRIMARY KEY (id);


--
-- Name: Attachment Attachment_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Attachment"
    ADD CONSTRAINT "Attachment_pkey" PRIMARY KEY (id);


--
-- Name: AuditLog AuditLog_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."AuditLog"
    ADD CONSTRAINT "AuditLog_pkey" PRIMARY KEY (id);


--
-- Name: BillingProfile BillingProfile_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."BillingProfile"
    ADD CONSTRAINT "BillingProfile_pkey" PRIMARY KEY (id);


--
-- Name: BonusConfig BonusConfig_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."BonusConfig"
    ADD CONSTRAINT "BonusConfig_pkey" PRIMARY KEY (id);


--
-- Name: ClientShareLink ClientShareLink_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientShareLink"
    ADD CONSTRAINT "ClientShareLink_pkey" PRIMARY KEY (id);


--
-- Name: ClientTaskRequest ClientTaskRequest_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientTaskRequest"
    ADD CONSTRAINT "ClientTaskRequest_pkey" PRIMARY KEY (id);


--
-- Name: Client Client_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Client"
    ADD CONSTRAINT "Client_pkey" PRIMARY KEY (id);


--
-- Name: CommentAttachment CommentAttachment_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."CommentAttachment"
    ADD CONSTRAINT "CommentAttachment_pkey" PRIMARY KEY (id);


--
-- Name: CommentReaction CommentReaction_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."CommentReaction"
    ADD CONSTRAINT "CommentReaction_pkey" PRIMARY KEY (id);


--
-- Name: Contact Contact_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Contact"
    ADD CONSTRAINT "Contact_pkey" PRIMARY KEY (id);


--
-- Name: DailyAvailability DailyAvailability_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_pkey" PRIMARY KEY (id);


--
-- Name: EmailVerificationToken EmailVerificationToken_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."EmailVerificationToken"
    ADD CONSTRAINT "EmailVerificationToken_pkey" PRIMARY KEY (id);


--
-- Name: ErrorDictionary ErrorDictionary_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorDictionary"
    ADD CONSTRAINT "ErrorDictionary_pkey" PRIMARY KEY (id);


--
-- Name: ErrorLog ErrorLog_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_pkey" PRIMARY KEY (id);


--
-- Name: Event Event_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Event"
    ADD CONSTRAINT "Event_pkey" PRIMARY KEY (id);


--
-- Name: GuestEmailVerification GuestEmailVerification_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."GuestEmailVerification"
    ADD CONSTRAINT "GuestEmailVerification_pkey" PRIMARY KEY (id);


--
-- Name: GuestSession GuestSession_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."GuestSession"
    ADD CONSTRAINT "GuestSession_pkey" PRIMARY KEY (id);


--
-- Name: GuestSubscription GuestSubscription_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."GuestSubscription"
    ADD CONSTRAINT "GuestSubscription_pkey" PRIMARY KEY (id);


--
-- Name: IntegrationToken IntegrationToken_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."IntegrationToken"
    ADD CONSTRAINT "IntegrationToken_pkey" PRIMARY KEY (id);


--
-- Name: InvoiceItem InvoiceItem_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."InvoiceItem"
    ADD CONSTRAINT "InvoiceItem_pkey" PRIMARY KEY (id);


--
-- Name: Invoice Invoice_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Invoice"
    ADD CONSTRAINT "Invoice_pkey" PRIMARY KEY (id);


--
-- Name: LoginAttempt LoginAttempt_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."LoginAttempt"
    ADD CONSTRAINT "LoginAttempt_pkey" PRIMARY KEY (id);


--
-- Name: MonthlyBonus MonthlyBonus_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyBonus"
    ADD CONSTRAINT "MonthlyBonus_pkey" PRIMARY KEY (id);


--
-- Name: MonthlyRank MonthlyRank_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyRank"
    ADD CONSTRAINT "MonthlyRank_pkey" PRIMARY KEY (id);


--
-- Name: NotificationPreference NotificationPreference_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."NotificationPreference"
    ADD CONSTRAINT "NotificationPreference_pkey" PRIMARY KEY (id);


--
-- Name: Notification Notification_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Notification"
    ADD CONSTRAINT "Notification_pkey" PRIMARY KEY (id);


--
-- Name: PasswordResetOTP PasswordResetOTP_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PasswordResetOTP"
    ADD CONSTRAINT "PasswordResetOTP_pkey" PRIMARY KEY (id);


--
-- Name: Payment Payment_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Payment"
    ADD CONSTRAINT "Payment_pkey" PRIMARY KEY (id);


--
-- Name: PayrollLock PayrollLock_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PayrollLock"
    ADD CONSTRAINT "PayrollLock_pkey" PRIMARY KEY (id);


--
-- Name: Payroll Payroll_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Payroll"
    ADD CONSTRAINT "Payroll_pkey" PRIMARY KEY (id);


--
-- Name: PerformanceMetric PerformanceMetric_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PerformanceMetric"
    ADD CONSTRAINT "PerformanceMetric_pkey" PRIMARY KEY (id);


--
-- Name: PriceTemplate PriceTemplate_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PriceTemplate"
    ADD CONSTRAINT "PriceTemplate_pkey" PRIMARY KEY (id);


--
-- Name: PricingRule PricingRule_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PricingRule"
    ADD CONSTRAINT "PricingRule_pkey" PRIMARY KEY (id);


--
-- Name: ProfileAccessRequest ProfileAccessRequest_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccessRequest"
    ADD CONSTRAINT "ProfileAccessRequest_pkey" PRIMARY KEY (id);


--
-- Name: ProfileAccess ProfileAccess_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccess"
    ADD CONSTRAINT "ProfileAccess_pkey" PRIMARY KEY (id);


--
-- Name: Profile Profile_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Profile"
    ADD CONSTRAINT "Profile_pkey" PRIMARY KEY (id);


--
-- Name: Project Project_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Project"
    ADD CONSTRAINT "Project_pkey" PRIMARY KEY (id);


--
-- Name: PushSubscription PushSubscription_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PushSubscription"
    ADD CONSTRAINT "PushSubscription_pkey" PRIMARY KEY (id);


--
-- Name: RateLimitBucket RateLimitBucket_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."RateLimitBucket"
    ADD CONSTRAINT "RateLimitBucket_pkey" PRIMARY KEY (key);


--
-- Name: Rating Rating_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Rating"
    ADD CONSTRAINT "Rating_pkey" PRIMARY KEY (id);


--
-- Name: ReviewActivity ReviewActivity_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewActivity"
    ADD CONSTRAINT "ReviewActivity_pkey" PRIMARY KEY (id);


--
-- Name: ReviewAsset ReviewAsset_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewAsset"
    ADD CONSTRAINT "ReviewAsset_pkey" PRIMARY KEY (id);


--
-- Name: ReviewComment ReviewComment_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewComment"
    ADD CONSTRAINT "ReviewComment_pkey" PRIMARY KEY (id);


--
-- Name: ReviewFolder ReviewFolder_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewFolder"
    ADD CONSTRAINT "ReviewFolder_pkey" PRIMARY KEY (id);


--
-- Name: ReviewVersion ReviewVersion_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewVersion"
    ADD CONSTRAINT "ReviewVersion_pkey" PRIMARY KEY (id);


--
-- Name: ScheduleException ScheduleException_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_pkey" PRIMARY KEY (id);


--
-- Name: ScheduleRule ScheduleRule_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_pkey" PRIMARY KEY (id);


--
-- Name: Session Session_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Session"
    ADD CONSTRAINT "Session_pkey" PRIMARY KEY (id);


--
-- Name: ShareLinkItem ShareLinkItem_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ShareLinkItem"
    ADD CONSTRAINT "ShareLinkItem_pkey" PRIMARY KEY (id);


--
-- Name: ShareLink ShareLink_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ShareLink"
    ADD CONSTRAINT "ShareLink_pkey" PRIMARY KEY (id);


--
-- Name: StudyPlaceProgress StudyPlaceProgress_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."StudyPlaceProgress"
    ADD CONSTRAINT "StudyPlaceProgress_pkey" PRIMARY KEY (id);


--
-- Name: TagCategory TagCategory_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TagCategory"
    ADD CONSTRAINT "TagCategory_pkey" PRIMARY KEY (id);


--
-- Name: TaskCommentReaction TaskCommentReaction_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskCommentReaction"
    ADD CONSTRAINT "TaskCommentReaction_pkey" PRIMARY KEY (id);


--
-- Name: TaskCommentReadState TaskCommentReadState_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskCommentReadState"
    ADD CONSTRAINT "TaskCommentReadState_pkey" PRIMARY KEY (id);


--
-- Name: TaskComment TaskComment_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskComment"
    ADD CONSTRAINT "TaskComment_pkey" PRIMARY KEY (id);


--
-- Name: TaskRawFootage TaskRawFootage_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskRawFootage"
    ADD CONSTRAINT "TaskRawFootage_pkey" PRIMARY KEY (id);


--
-- Name: TaskTag TaskTag_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskTag"
    ADD CONSTRAINT "TaskTag_pkey" PRIMARY KEY (id);


--
-- Name: Task Task_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_pkey" PRIMARY KEY (id);


--
-- Name: UploadSession UploadSession_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."UploadSession"
    ADD CONSTRAINT "UploadSession_pkey" PRIMARY KEY (id);


--
-- Name: UserPresence UserPresence_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."UserPresence"
    ADD CONSTRAINT "UserPresence_pkey" PRIMARY KEY ("userId");


--
-- Name: User User_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."User"
    ADD CONSTRAINT "User_pkey" PRIMARY KEY (id);


--
-- Name: WebhookEvent WebhookEvent_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WebhookEvent"
    ADD CONSTRAINT "WebhookEvent_pkey" PRIMARY KEY (id);


--
-- Name: WikiPage WikiPage_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WikiPage"
    ADD CONSTRAINT "WikiPage_pkey" PRIMARY KEY (id);


--
-- Name: WorkspaceInvitation WorkspaceInvitation_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceInvitation"
    ADD CONSTRAINT "WorkspaceInvitation_pkey" PRIMARY KEY (id);


--
-- Name: WorkspaceMember WorkspaceMember_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceMember"
    ADD CONSTRAINT "WorkspaceMember_pkey" PRIMARY KEY (id);


--
-- Name: Workspace Workspace_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Workspace"
    ADD CONSTRAINT "Workspace_pkey" PRIMARY KEY (id);


--
-- Name: account_userId_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX "account_userId_idx" ON neon_auth.account USING btree ("userId");


--
-- Name: invitation_email_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX invitation_email_idx ON neon_auth.invitation USING btree (email);


--
-- Name: invitation_organizationId_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX "invitation_organizationId_idx" ON neon_auth.invitation USING btree ("organizationId");


--
-- Name: member_organizationId_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX "member_organizationId_idx" ON neon_auth.member USING btree ("organizationId");


--
-- Name: member_userId_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX "member_userId_idx" ON neon_auth.member USING btree ("userId");


--
-- Name: organization_slug_uidx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE UNIQUE INDEX organization_slug_uidx ON neon_auth.organization USING btree (slug);


--
-- Name: session_userId_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX "session_userId_idx" ON neon_auth.session USING btree ("userId");


--
-- Name: verification_identifier_idx; Type: INDEX; Schema: neon_auth; Owner: -
--

CREATE INDEX verification_identifier_idx ON neon_auth.verification USING btree (identifier);


--
-- Name: Agency_code_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "Agency_code_key" ON public."Agency" USING btree (code);


--
-- Name: Attachment_wikiPageId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Attachment_wikiPageId_idx" ON public."Attachment" USING btree ("wikiPageId");


--
-- Name: AuditLog_action_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "AuditLog_action_idx" ON public."AuditLog" USING btree (action);


--
-- Name: AuditLog_userId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "AuditLog_userId_createdAt_idx" ON public."AuditLog" USING btree ("userId", "createdAt");


--
-- Name: AuditLog_workspaceId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "AuditLog_workspaceId_createdAt_idx" ON public."AuditLog" USING btree ("workspaceId", "createdAt");


--
-- Name: BonusConfig_profileId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "BonusConfig_profileId_key" ON public."BonusConfig" USING btree ("profileId");


--
-- Name: ClientShareLink_clientId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ClientShareLink_clientId_idx" ON public."ClientShareLink" USING btree ("clientId");


--
-- Name: ClientShareLink_notifyEmailUnsubToken_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ClientShareLink_notifyEmailUnsubToken_key" ON public."ClientShareLink" USING btree ("notifyEmailUnsubToken");


--
-- Name: ClientShareLink_profileId_revokedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ClientShareLink_profileId_revokedAt_idx" ON public."ClientShareLink" USING btree ("profileId", "revokedAt");


--
-- Name: ClientShareLink_tokenHash_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ClientShareLink_tokenHash_key" ON public."ClientShareLink" USING btree ("tokenHash");


--
-- Name: ClientTaskRequest_clientId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ClientTaskRequest_clientId_status_idx" ON public."ClientTaskRequest" USING btree ("clientId", status);


--
-- Name: ClientTaskRequest_viaShareLinkId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ClientTaskRequest_viaShareLinkId_idx" ON public."ClientTaskRequest" USING btree ("viaShareLinkId");


--
-- Name: ClientTaskRequest_workspaceId_profileId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ClientTaskRequest_workspaceId_profileId_status_idx" ON public."ClientTaskRequest" USING btree ("workspaceId", "profileId", status);


--
-- Name: Client_profileId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Client_profileId_status_idx" ON public."Client" USING btree ("profileId", status);


--
-- Name: Client_status_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Client_status_deletedAt_idx" ON public."Client" USING btree (status, "deletedAt");


--
-- Name: CommentAttachment_commentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "CommentAttachment_commentId_idx" ON public."CommentAttachment" USING btree ("commentId");


--
-- Name: CommentReaction_commentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "CommentReaction_commentId_idx" ON public."CommentReaction" USING btree ("commentId");


--
-- Name: CommentReaction_commentId_reactorKey_emoji_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "CommentReaction_commentId_reactorKey_emoji_key" ON public."CommentReaction" USING btree ("commentId", "reactorKey", emoji);


--
-- Name: Contact_receiverId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Contact_receiverId_status_idx" ON public."Contact" USING btree ("receiverId", status);


--
-- Name: Contact_requesterId_receiverId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "Contact_requesterId_receiverId_key" ON public."Contact" USING btree ("requesterId", "receiverId");


--
-- Name: Contact_requesterId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Contact_requesterId_status_idx" ON public."Contact" USING btree ("requesterId", status);


--
-- Name: DailyAvailability_userId_date_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "DailyAvailability_userId_date_idx" ON public."DailyAvailability" USING btree ("userId", date);


--
-- Name: DailyAvailability_userId_date_workspaceId_profileId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "DailyAvailability_userId_date_workspaceId_profileId_key" ON public."DailyAvailability" USING btree ("userId", date, "workspaceId", "profileId");


--
-- Name: DailyAvailability_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "DailyAvailability_workspaceId_idx" ON public."DailyAvailability" USING btree ("workspaceId");


--
-- Name: EmailVerificationToken_expiresAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "EmailVerificationToken_expiresAt_idx" ON public."EmailVerificationToken" USING btree ("expiresAt");


--
-- Name: EmailVerificationToken_tokenHash_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "EmailVerificationToken_tokenHash_key" ON public."EmailVerificationToken" USING btree ("tokenHash");


--
-- Name: EmailVerificationToken_userId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "EmailVerificationToken_userId_idx" ON public."EmailVerificationToken" USING btree ("userId");


--
-- Name: EmailVerificationToken_userId_purpose_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "EmailVerificationToken_userId_purpose_idx" ON public."EmailVerificationToken" USING btree ("userId", purpose);


--
-- Name: ErrorDictionary_code_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ErrorDictionary_code_key" ON public."ErrorDictionary" USING btree (code);


--
-- Name: ErrorLog_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ErrorLog_createdAt_idx" ON public."ErrorLog" USING btree ("createdAt");


--
-- Name: ErrorLog_taskId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ErrorLog_taskId_idx" ON public."ErrorLog" USING btree ("taskId");


--
-- Name: ErrorLog_userId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ErrorLog_userId_idx" ON public."ErrorLog" USING btree ("userId");


--
-- Name: ErrorLog_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ErrorLog_workspaceId_idx" ON public."ErrorLog" USING btree ("workspaceId");


--
-- Name: Event_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Event_createdAt_idx" ON public."Event" USING btree ("createdAt");


--
-- Name: Event_featureName_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Event_featureName_idx" ON public."Event" USING btree ("featureName");


--
-- Name: GuestEmailVerification_email_shareLinkId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "GuestEmailVerification_email_shareLinkId_createdAt_idx" ON public."GuestEmailVerification" USING btree (email, "shareLinkId", "createdAt");


--
-- Name: GuestSession_shareLinkId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "GuestSession_shareLinkId_idx" ON public."GuestSession" USING btree ("shareLinkId");


--
-- Name: GuestSession_tokenHash_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "GuestSession_tokenHash_key" ON public."GuestSession" USING btree ("tokenHash");


--
-- Name: GuestSubscription_assetId_unsubscribedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "GuestSubscription_assetId_unsubscribedAt_idx" ON public."GuestSubscription" USING btree ("assetId", "unsubscribedAt");


--
-- Name: GuestSubscription_email_assetId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "GuestSubscription_email_assetId_key" ON public."GuestSubscription" USING btree (email, "assetId");


--
-- Name: GuestSubscription_unsubscribeToken_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "GuestSubscription_unsubscribeToken_key" ON public."GuestSubscription" USING btree ("unsubscribeToken");


--
-- Name: IntegrationToken_userId_workspaceId_provider_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "IntegrationToken_userId_workspaceId_provider_key" ON public."IntegrationToken" USING btree ("userId", "workspaceId", provider);


--
-- Name: IntegrationToken_workspaceId_provider_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "IntegrationToken_workspaceId_provider_idx" ON public."IntegrationToken" USING btree ("workspaceId", provider);


--
-- Name: Invoice_invoiceNumber_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "Invoice_invoiceNumber_key" ON public."Invoice" USING btree ("invoiceNumber");


--
-- Name: LoginAttempt_emailTried_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "LoginAttempt_emailTried_createdAt_idx" ON public."LoginAttempt" USING btree ("emailTried", "createdAt");


--
-- Name: LoginAttempt_ipAddress_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "LoginAttempt_ipAddress_createdAt_idx" ON public."LoginAttempt" USING btree ("ipAddress", "createdAt");


--
-- Name: LoginAttempt_userId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "LoginAttempt_userId_createdAt_idx" ON public."LoginAttempt" USING btree ("userId", "createdAt");


--
-- Name: MonthlyBonus_userId_month_year_workspaceId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "MonthlyBonus_userId_month_year_workspaceId_key" ON public."MonthlyBonus" USING btree ("userId", month, year, "workspaceId");


--
-- Name: MonthlyRank_rank_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "MonthlyRank_rank_idx" ON public."MonthlyRank" USING btree (rank);


--
-- Name: MonthlyRank_userId_month_year_workspaceId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "MonthlyRank_userId_month_year_workspaceId_key" ON public."MonthlyRank" USING btree ("userId", month, year, "workspaceId");


--
-- Name: NotificationPreference_userId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "NotificationPreference_userId_key" ON public."NotificationPreference" USING btree ("userId");


--
-- Name: Notification_userId_isRead_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Notification_userId_isRead_createdAt_idx" ON public."Notification" USING btree ("userId", "isRead", "createdAt");


--
-- Name: Notification_userId_type_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Notification_userId_type_createdAt_idx" ON public."Notification" USING btree ("userId", type, "createdAt");


--
-- Name: PasswordResetOTP_expiresAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PasswordResetOTP_expiresAt_idx" ON public."PasswordResetOTP" USING btree ("expiresAt");


--
-- Name: PasswordResetOTP_userId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PasswordResetOTP_userId_createdAt_idx" ON public."PasswordResetOTP" USING btree ("userId", "createdAt");


--
-- Name: PasswordResetOTP_userId_purpose_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PasswordResetOTP_userId_purpose_idx" ON public."PasswordResetOTP" USING btree ("userId", purpose);


--
-- Name: Payment_workspaceId_clientId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Payment_workspaceId_clientId_idx" ON public."Payment" USING btree ("workspaceId", "clientId");


--
-- Name: Payment_workspaceId_paidAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Payment_workspaceId_paidAt_idx" ON public."Payment" USING btree ("workspaceId", "paidAt");


--
-- Name: PayrollLock_month_year_workspaceId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "PayrollLock_month_year_workspaceId_key" ON public."PayrollLock" USING btree (month, year, "workspaceId");


--
-- Name: Payroll_userId_month_year_workspaceId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "Payroll_userId_month_year_workspaceId_key" ON public."Payroll" USING btree ("userId", month, year, "workspaceId");


--
-- Name: PerformanceMetric_userId_month_year_workspaceId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "PerformanceMetric_userId_month_year_workspaceId_key" ON public."PerformanceMetric" USING btree ("userId", month, year, "workspaceId");


--
-- Name: PriceTemplate_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PriceTemplate_workspaceId_idx" ON public."PriceTemplate" USING btree ("workspaceId");


--
-- Name: PricingRule_workspaceId_clientId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PricingRule_workspaceId_clientId_idx" ON public."PricingRule" USING btree ("workspaceId", "clientId");


--
-- Name: PricingRule_workspaceId_isDefault_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PricingRule_workspaceId_isDefault_idx" ON public."PricingRule" USING btree ("workspaceId", "isDefault");


--
-- Name: ProfileAccessRequest_userId_targetProfileId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ProfileAccessRequest_userId_targetProfileId_key" ON public."ProfileAccessRequest" USING btree ("userId", "targetProfileId");


--
-- Name: ProfileAccess_profileId_role_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ProfileAccess_profileId_role_idx" ON public."ProfileAccess" USING btree ("profileId", role);


--
-- Name: ProfileAccess_userId_grantedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ProfileAccess_userId_grantedAt_idx" ON public."ProfileAccess" USING btree ("userId", "grantedAt");


--
-- Name: ProfileAccess_userId_profileId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ProfileAccess_userId_profileId_key" ON public."ProfileAccess" USING btree ("userId", "profileId");


--
-- Name: Profile_status_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Profile_status_deletedAt_idx" ON public."Profile" USING btree (status, "deletedAt");


--
-- Name: PushSubscription_endpoint_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "PushSubscription_endpoint_key" ON public."PushSubscription" USING btree (endpoint);


--
-- Name: PushSubscription_userId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "PushSubscription_userId_idx" ON public."PushSubscription" USING btree ("userId");


--
-- Name: Rating_clientId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Rating_clientId_idx" ON public."Rating" USING btree ("clientId");


--
-- Name: Rating_staffId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Rating_staffId_idx" ON public."Rating" USING btree ("staffId");


--
-- Name: Rating_taskId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "Rating_taskId_key" ON public."Rating" USING btree ("taskId");


--
-- Name: Rating_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Rating_workspaceId_idx" ON public."Rating" USING btree ("workspaceId");


--
-- Name: ReviewActivity_assetId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewActivity_assetId_createdAt_idx" ON public."ReviewActivity" USING btree ("assetId", "createdAt" DESC);


--
-- Name: ReviewActivity_shareLinkId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewActivity_shareLinkId_createdAt_idx" ON public."ReviewActivity" USING btree ("shareLinkId", "createdAt");


--
-- Name: ReviewActivity_taskId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewActivity_taskId_createdAt_idx" ON public."ReviewActivity" USING btree ("taskId", "createdAt" DESC);


--
-- Name: ReviewActivity_workspaceId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewActivity_workspaceId_createdAt_idx" ON public."ReviewActivity" USING btree ("workspaceId", "createdAt" DESC);


--
-- Name: ReviewAsset_currentVersionId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ReviewAsset_currentVersionId_key" ON public."ReviewAsset" USING btree ("currentVersionId");


--
-- Name: ReviewAsset_deleteBatchId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewAsset_deleteBatchId_idx" ON public."ReviewAsset" USING btree ("deleteBatchId");


--
-- Name: ReviewAsset_folderId_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewAsset_folderId_deletedAt_idx" ON public."ReviewAsset" USING btree ("folderId", "deletedAt");


--
-- Name: ReviewAsset_taskId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewAsset_taskId_idx" ON public."ReviewAsset" USING btree ("taskId");


--
-- Name: ReviewAsset_workspaceId_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewAsset_workspaceId_deletedAt_idx" ON public."ReviewAsset" USING btree ("workspaceId", "deletedAt");


--
-- Name: ReviewComment_authorId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewComment_authorId_idx" ON public."ReviewComment" USING btree ("authorId");


--
-- Name: ReviewComment_parentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewComment_parentId_idx" ON public."ReviewComment" USING btree ("parentId");


--
-- Name: ReviewComment_versionId_isInternal_deletedAt_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewComment_versionId_isInternal_deletedAt_createdAt_idx" ON public."ReviewComment" USING btree ("versionId", "isInternal", "deletedAt", "createdAt");


--
-- Name: ReviewComment_versionId_timecodeMs_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewComment_versionId_timecodeMs_idx" ON public."ReviewComment" USING btree ("versionId", "timecodeMs");


--
-- Name: ReviewFolder_deleteBatchId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewFolder_deleteBatchId_idx" ON public."ReviewFolder" USING btree ("deleteBatchId");


--
-- Name: ReviewFolder_path_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewFolder_path_idx" ON public."ReviewFolder" USING btree (path varchar_pattern_ops);


--
-- Name: ReviewFolder_systemKey_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ReviewFolder_systemKey_key" ON public."ReviewFolder" USING btree ("systemKey");


--
-- Name: ReviewFolder_workspaceId_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewFolder_workspaceId_deletedAt_idx" ON public."ReviewFolder" USING btree ("workspaceId", "deletedAt");


--
-- Name: ReviewFolder_workspaceId_parentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewFolder_workspaceId_parentId_idx" ON public."ReviewFolder" USING btree ("workspaceId", "parentId");


--
-- Name: ReviewVersion_assetId_versionNumber_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ReviewVersion_assetId_versionNumber_key" ON public."ReviewVersion" USING btree ("assetId", "versionNumber");


--
-- Name: ReviewVersion_deleteBatchId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewVersion_deleteBatchId_idx" ON public."ReviewVersion" USING btree ("deleteBatchId");


--
-- Name: ReviewVersion_muxAssetId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ReviewVersion_muxAssetId_key" ON public."ReviewVersion" USING btree ("muxAssetId");


--
-- Name: ReviewVersion_pipelineStatus_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewVersion_pipelineStatus_idx" ON public."ReviewVersion" USING btree ("pipelineStatus");


--
-- Name: ReviewVersion_uploaderId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewVersion_uploaderId_idx" ON public."ReviewVersion" USING btree ("uploaderId");


--
-- Name: ReviewVersion_workspaceId_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ReviewVersion_workspaceId_deletedAt_idx" ON public."ReviewVersion" USING btree ("workspaceId", "deletedAt");


--
-- Name: ScheduleException_userId_date_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ScheduleException_userId_date_idx" ON public."ScheduleException" USING btree ("userId", date);


--
-- Name: ScheduleException_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ScheduleException_workspaceId_idx" ON public."ScheduleException" USING btree ("workspaceId");


--
-- Name: ScheduleRule_userId_dayOfWeek_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ScheduleRule_userId_dayOfWeek_idx" ON public."ScheduleRule" USING btree ("userId", "dayOfWeek");


--
-- Name: ScheduleRule_userId_dayOfWeek_workspaceId_profileId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ScheduleRule_userId_dayOfWeek_workspaceId_profileId_key" ON public."ScheduleRule" USING btree ("userId", "dayOfWeek", "workspaceId", "profileId");


--
-- Name: ScheduleRule_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ScheduleRule_workspaceId_idx" ON public."ScheduleRule" USING btree ("workspaceId");


--
-- Name: Session_startTime_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Session_startTime_idx" ON public."Session" USING btree ("startTime");


--
-- Name: Session_workspaceId_countryCode_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Session_workspaceId_countryCode_idx" ON public."Session" USING btree ("workspaceId", "countryCode");


--
-- Name: ShareLinkItem_assetId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ShareLinkItem_assetId_idx" ON public."ShareLinkItem" USING btree ("assetId");


--
-- Name: ShareLinkItem_folderId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ShareLinkItem_folderId_idx" ON public."ShareLinkItem" USING btree ("folderId");


--
-- Name: ShareLinkItem_shareLinkId_assetId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ShareLinkItem_shareLinkId_assetId_key" ON public."ShareLinkItem" USING btree ("shareLinkId", "assetId");


--
-- Name: ShareLinkItem_shareLinkId_folderId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ShareLinkItem_shareLinkId_folderId_key" ON public."ShareLinkItem" USING btree ("shareLinkId", "folderId");


--
-- Name: ShareLink_slug_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "ShareLink_slug_key" ON public."ShareLink" USING btree (slug);


--
-- Name: ShareLink_taskId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ShareLink_taskId_idx" ON public."ShareLink" USING btree ("taskId");


--
-- Name: ShareLink_workspaceId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "ShareLink_workspaceId_createdAt_idx" ON public."ShareLink" USING btree ("workspaceId", "createdAt");


--
-- Name: StudyPlaceProgress_workspaceId_userId_studySetId_bookmarked_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "StudyPlaceProgress_workspaceId_userId_studySetId_bookmarked_idx" ON public."StudyPlaceProgress" USING btree ("workspaceId", "userId", "studySetId", bookmarked);


--
-- Name: StudyPlaceProgress_workspaceId_userId_studySetId_nextReview_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "StudyPlaceProgress_workspaceId_userId_studySetId_nextReview_idx" ON public."StudyPlaceProgress" USING btree ("workspaceId", "userId", "studySetId", "nextReviewAt");


--
-- Name: StudyPlaceProgress_workspaceId_userId_studySetId_questionId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "StudyPlaceProgress_workspaceId_userId_studySetId_questionId_key" ON public."StudyPlaceProgress" USING btree ("workspaceId", "userId", "studySetId", "questionId");


--
-- Name: TagCategory_profileId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TagCategory_profileId_idx" ON public."TagCategory" USING btree ("profileId");


--
-- Name: TagCategory_userId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TagCategory_userId_idx" ON public."TagCategory" USING btree ("userId");


--
-- Name: TagCategory_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TagCategory_workspaceId_idx" ON public."TagCategory" USING btree ("workspaceId");


--
-- Name: TaskCommentReaction_commentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskCommentReaction_commentId_idx" ON public."TaskCommentReaction" USING btree ("commentId");


--
-- Name: TaskCommentReadState_userId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskCommentReadState_userId_idx" ON public."TaskCommentReadState" USING btree ("userId");


--
-- Name: TaskCommentReadState_userId_taskId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "TaskCommentReadState_userId_taskId_key" ON public."TaskCommentReadState" USING btree ("userId", "taskId");


--
-- Name: TaskComment_actionAssignedToId_actionResolvedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskComment_actionAssignedToId_actionResolvedAt_idx" ON public."TaskComment" USING btree ("actionAssignedToId", "actionResolvedAt");


--
-- Name: TaskComment_parentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskComment_parentId_idx" ON public."TaskComment" USING btree ("parentId");


--
-- Name: TaskComment_taskId_createdAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskComment_taskId_createdAt_idx" ON public."TaskComment" USING btree ("taskId", "createdAt");


--
-- Name: TaskComment_taskId_pinnedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskComment_taskId_pinnedAt_idx" ON public."TaskComment" USING btree ("taskId", "pinnedAt");


--
-- Name: TaskComment_taskId_visibility_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskComment_taskId_visibility_idx" ON public."TaskComment" USING btree ("taskId", visibility);


--
-- Name: TaskRawFootage_taskId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskRawFootage_taskId_idx" ON public."TaskRawFootage" USING btree ("taskId");


--
-- Name: TaskRawFootage_taskId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "TaskRawFootage_taskId_key" ON public."TaskRawFootage" USING btree ("taskId");


--
-- Name: TaskTag_tagCategoryId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskTag_tagCategoryId_idx" ON public."TaskTag" USING btree ("tagCategoryId");


--
-- Name: TaskTag_taskId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "TaskTag_taskId_idx" ON public."TaskTag" USING btree ("taskId");


--
-- Name: TaskTag_taskId_tagCategoryId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "TaskTag_taskId_tagCategoryId_key" ON public."TaskTag" USING btree ("taskId", "tagCategoryId");


--
-- Name: Task_assignedById_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Task_assignedById_idx" ON public."Task" USING btree ("assignedById");


--
-- Name: Task_workspaceId_isArchived_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Task_workspaceId_isArchived_idx" ON public."Task" USING btree ("workspaceId", "isArchived");


--
-- Name: Task_workspaceId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Task_workspaceId_status_idx" ON public."Task" USING btree ("workspaceId", status);


--
-- Name: UploadSession_expiresAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "UploadSession_expiresAt_idx" ON public."UploadSession" USING btree ("expiresAt");


--
-- Name: UploadSession_idempotencyKey_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "UploadSession_idempotencyKey_key" ON public."UploadSession" USING btree ("idempotencyKey");


--
-- Name: UploadSession_versionId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "UploadSession_versionId_idx" ON public."UploadSession" USING btree ("versionId");


--
-- Name: UserPresence_status_lastHeartbeat_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "UserPresence_status_lastHeartbeat_idx" ON public."UserPresence" USING btree (status, "lastHeartbeat");


--
-- Name: User_email_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "User_email_idx" ON public."User" USING btree (email);


--
-- Name: User_googleId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "User_googleId_key" ON public."User" USING btree ("googleId");


--
-- Name: User_lockedUntil_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "User_lockedUntil_idx" ON public."User" USING btree ("lockedUntil");


--
-- Name: User_username_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "User_username_key" ON public."User" USING btree (username);


--
-- Name: WebhookEvent_provider_type_receivedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WebhookEvent_provider_type_receivedAt_idx" ON public."WebhookEvent" USING btree (provider, type, "receivedAt");


--
-- Name: WikiPage_parentId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WikiPage_parentId_idx" ON public."WikiPage" USING btree ("parentId");


--
-- Name: WikiPage_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WikiPage_workspaceId_idx" ON public."WikiPage" USING btree ("workspaceId");


--
-- Name: WorkspaceInvitation_expiresAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WorkspaceInvitation_expiresAt_idx" ON public."WorkspaceInvitation" USING btree ("expiresAt");


--
-- Name: WorkspaceInvitation_invitedUserId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WorkspaceInvitation_invitedUserId_status_idx" ON public."WorkspaceInvitation" USING btree ("invitedUserId", status);


--
-- Name: WorkspaceInvitation_token_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WorkspaceInvitation_token_idx" ON public."WorkspaceInvitation" USING btree (token);


--
-- Name: WorkspaceInvitation_token_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "WorkspaceInvitation_token_key" ON public."WorkspaceInvitation" USING btree (token);


--
-- Name: WorkspaceInvitation_workspaceId_invitedUserId_status_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "WorkspaceInvitation_workspaceId_invitedUserId_status_key" ON public."WorkspaceInvitation" USING btree ("workspaceId", "invitedUserId", status);


--
-- Name: WorkspaceInvitation_workspaceId_status_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WorkspaceInvitation_workspaceId_status_idx" ON public."WorkspaceInvitation" USING btree ("workspaceId", status);


--
-- Name: WorkspaceMember_userId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WorkspaceMember_userId_idx" ON public."WorkspaceMember" USING btree ("userId");


--
-- Name: WorkspaceMember_userId_workspaceId_key; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX "WorkspaceMember_userId_workspaceId_key" ON public."WorkspaceMember" USING btree ("userId", "workspaceId");


--
-- Name: WorkspaceMember_workspaceId_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "WorkspaceMember_workspaceId_idx" ON public."WorkspaceMember" USING btree ("workspaceId");


--
-- Name: Workspace_name_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Workspace_name_idx" ON public."Workspace" USING btree (name);


--
-- Name: Workspace_status_deletedAt_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX "Workspace_status_deletedAt_idx" ON public."Workspace" USING btree (status, "deletedAt");


--
-- Name: review_asset_name_per_folder; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX review_asset_name_per_folder ON public."ReviewAsset" USING btree ("folderId", lower(name)) WHERE ("deletedAt" IS NULL);


--
-- Name: review_folder_name_per_parent; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX review_folder_name_per_parent ON public."ReviewFolder" USING btree ("parentId", lower(name)) WHERE (("deletedAt" IS NULL) AND ("parentId" IS NOT NULL));


--
-- Name: account account_userId_fkey; Type: FK CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.account
    ADD CONSTRAINT "account_userId_fkey" FOREIGN KEY ("userId") REFERENCES neon_auth."user"(id) ON DELETE CASCADE;


--
-- Name: invitation invitation_inviterId_fkey; Type: FK CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.invitation
    ADD CONSTRAINT "invitation_inviterId_fkey" FOREIGN KEY ("inviterId") REFERENCES neon_auth."user"(id) ON DELETE CASCADE;


--
-- Name: invitation invitation_organizationId_fkey; Type: FK CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.invitation
    ADD CONSTRAINT "invitation_organizationId_fkey" FOREIGN KEY ("organizationId") REFERENCES neon_auth.organization(id) ON DELETE CASCADE;


--
-- Name: member member_organizationId_fkey; Type: FK CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.member
    ADD CONSTRAINT "member_organizationId_fkey" FOREIGN KEY ("organizationId") REFERENCES neon_auth.organization(id) ON DELETE CASCADE;


--
-- Name: member member_userId_fkey; Type: FK CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.member
    ADD CONSTRAINT "member_userId_fkey" FOREIGN KEY ("userId") REFERENCES neon_auth."user"(id) ON DELETE CASCADE;


--
-- Name: session session_userId_fkey; Type: FK CONSTRAINT; Schema: neon_auth; Owner: -
--

ALTER TABLE ONLY neon_auth.session
    ADD CONSTRAINT "session_userId_fkey" FOREIGN KEY ("userId") REFERENCES neon_auth."user"(id) ON DELETE CASCADE;


--
-- Name: Agency Agency_ownerId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Agency"
    ADD CONSTRAINT "Agency_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Agency Agency_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Agency"
    ADD CONSTRAINT "Agency_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Attachment Attachment_wikiPageId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Attachment"
    ADD CONSTRAINT "Attachment_wikiPageId_fkey" FOREIGN KEY ("wikiPageId") REFERENCES public."WikiPage"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: AuditLog AuditLog_actorUserId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."AuditLog"
    ADD CONSTRAINT "AuditLog_actorUserId_fkey" FOREIGN KEY ("actorUserId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: AuditLog AuditLog_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."AuditLog"
    ADD CONSTRAINT "AuditLog_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: AuditLog AuditLog_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."AuditLog"
    ADD CONSTRAINT "AuditLog_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: BillingProfile BillingProfile_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."BillingProfile"
    ADD CONSTRAINT "BillingProfile_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: BonusConfig BonusConfig_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."BonusConfig"
    ADD CONSTRAINT "BonusConfig_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ClientShareLink ClientShareLink_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientShareLink"
    ADD CONSTRAINT "ClientShareLink_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ClientShareLink ClientShareLink_createdById_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientShareLink"
    ADD CONSTRAINT "ClientShareLink_createdById_fkey" FOREIGN KEY ("createdById") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ClientShareLink ClientShareLink_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientShareLink"
    ADD CONSTRAINT "ClientShareLink_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ClientTaskRequest ClientTaskRequest_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientTaskRequest"
    ADD CONSTRAINT "ClientTaskRequest_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ClientTaskRequest ClientTaskRequest_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ClientTaskRequest"
    ADD CONSTRAINT "ClientTaskRequest_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Client Client_mergedIntoId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Client"
    ADD CONSTRAINT "Client_mergedIntoId_fkey" FOREIGN KEY ("mergedIntoId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Client Client_parentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Client"
    ADD CONSTRAINT "Client_parentId_fkey" FOREIGN KEY ("parentId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Client Client_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Client"
    ADD CONSTRAINT "Client_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Client Client_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Client"
    ADD CONSTRAINT "Client_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: CommentAttachment CommentAttachment_commentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."CommentAttachment"
    ADD CONSTRAINT "CommentAttachment_commentId_fkey" FOREIGN KEY ("commentId") REFERENCES public."ReviewComment"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: CommentReaction CommentReaction_commentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."CommentReaction"
    ADD CONSTRAINT "CommentReaction_commentId_fkey" FOREIGN KEY ("commentId") REFERENCES public."ReviewComment"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: CommentReaction CommentReaction_guestSessionId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."CommentReaction"
    ADD CONSTRAINT "CommentReaction_guestSessionId_fkey" FOREIGN KEY ("guestSessionId") REFERENCES public."GuestSession"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Contact Contact_receiverId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Contact"
    ADD CONSTRAINT "Contact_receiverId_fkey" FOREIGN KEY ("receiverId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Contact Contact_requesterId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Contact"
    ADD CONSTRAINT "Contact_requesterId_fkey" FOREIGN KEY ("requesterId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: DailyAvailability DailyAvailability_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: DailyAvailability DailyAvailability_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: DailyAvailability DailyAvailability_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."DailyAvailability"
    ADD CONSTRAINT "DailyAvailability_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: EmailVerificationToken EmailVerificationToken_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."EmailVerificationToken"
    ADD CONSTRAINT "EmailVerificationToken_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ErrorLog ErrorLog_detectedById_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_detectedById_fkey" FOREIGN KEY ("detectedById") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ErrorLog ErrorLog_errorId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_errorId_fkey" FOREIGN KEY ("errorId") REFERENCES public."ErrorDictionary"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ErrorLog ErrorLog_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ErrorLog ErrorLog_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ErrorLog ErrorLog_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ErrorLog ErrorLog_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ErrorLog"
    ADD CONSTRAINT "ErrorLog_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Event Event_sessionId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Event"
    ADD CONSTRAINT "Event_sessionId_fkey" FOREIGN KEY ("sessionId") REFERENCES public."Session"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Event Event_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Event"
    ADD CONSTRAINT "Event_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: GuestSession GuestSession_shareLinkId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."GuestSession"
    ADD CONSTRAINT "GuestSession_shareLinkId_fkey" FOREIGN KEY ("shareLinkId") REFERENCES public."ShareLink"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: GuestSubscription GuestSubscription_assetId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."GuestSubscription"
    ADD CONSTRAINT "GuestSubscription_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES public."ReviewAsset"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: IntegrationToken IntegrationToken_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."IntegrationToken"
    ADD CONSTRAINT "IntegrationToken_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: IntegrationToken IntegrationToken_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."IntegrationToken"
    ADD CONSTRAINT "IntegrationToken_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: InvoiceItem InvoiceItem_invoiceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."InvoiceItem"
    ADD CONSTRAINT "InvoiceItem_invoiceId_fkey" FOREIGN KEY ("invoiceId") REFERENCES public."Invoice"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: InvoiceItem InvoiceItem_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."InvoiceItem"
    ADD CONSTRAINT "InvoiceItem_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Invoice Invoice_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Invoice"
    ADD CONSTRAINT "Invoice_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: Invoice Invoice_clientUserId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Invoice"
    ADD CONSTRAINT "Invoice_clientUserId_fkey" FOREIGN KEY ("clientUserId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Invoice Invoice_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Invoice"
    ADD CONSTRAINT "Invoice_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Invoice Invoice_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Invoice"
    ADD CONSTRAINT "Invoice_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: LoginAttempt LoginAttempt_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."LoginAttempt"
    ADD CONSTRAINT "LoginAttempt_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: MonthlyBonus MonthlyBonus_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyBonus"
    ADD CONSTRAINT "MonthlyBonus_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: MonthlyBonus MonthlyBonus_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyBonus"
    ADD CONSTRAINT "MonthlyBonus_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: MonthlyBonus MonthlyBonus_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyBonus"
    ADD CONSTRAINT "MonthlyBonus_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: MonthlyRank MonthlyRank_payrollLockId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyRank"
    ADD CONSTRAINT "MonthlyRank_payrollLockId_fkey" FOREIGN KEY ("payrollLockId") REFERENCES public."PayrollLock"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: MonthlyRank MonthlyRank_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyRank"
    ADD CONSTRAINT "MonthlyRank_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: MonthlyRank MonthlyRank_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyRank"
    ADD CONSTRAINT "MonthlyRank_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: MonthlyRank MonthlyRank_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."MonthlyRank"
    ADD CONSTRAINT "MonthlyRank_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: NotificationPreference NotificationPreference_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."NotificationPreference"
    ADD CONSTRAINT "NotificationPreference_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Notification Notification_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Notification"
    ADD CONSTRAINT "Notification_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: PasswordResetOTP PasswordResetOTP_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PasswordResetOTP"
    ADD CONSTRAINT "PasswordResetOTP_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: PayrollLock PayrollLock_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PayrollLock"
    ADD CONSTRAINT "PayrollLock_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: PayrollLock PayrollLock_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PayrollLock"
    ADD CONSTRAINT "PayrollLock_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: Payroll Payroll_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Payroll"
    ADD CONSTRAINT "Payroll_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Payroll Payroll_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Payroll"
    ADD CONSTRAINT "Payroll_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: Payroll Payroll_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Payroll"
    ADD CONSTRAINT "Payroll_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: PerformanceMetric PerformanceMetric_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PerformanceMetric"
    ADD CONSTRAINT "PerformanceMetric_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: PerformanceMetric PerformanceMetric_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PerformanceMetric"
    ADD CONSTRAINT "PerformanceMetric_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: PerformanceMetric PerformanceMetric_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PerformanceMetric"
    ADD CONSTRAINT "PerformanceMetric_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: PricingRule PricingRule_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PricingRule"
    ADD CONSTRAINT "PricingRule_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: PricingRule PricingRule_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PricingRule"
    ADD CONSTRAINT "PricingRule_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ProfileAccessRequest ProfileAccessRequest_approvedById_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccessRequest"
    ADD CONSTRAINT "ProfileAccessRequest_approvedById_fkey" FOREIGN KEY ("approvedById") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ProfileAccessRequest ProfileAccessRequest_requestedById_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccessRequest"
    ADD CONSTRAINT "ProfileAccessRequest_requestedById_fkey" FOREIGN KEY ("requestedById") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ProfileAccessRequest ProfileAccessRequest_targetProfileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccessRequest"
    ADD CONSTRAINT "ProfileAccessRequest_targetProfileId_fkey" FOREIGN KEY ("targetProfileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ProfileAccessRequest ProfileAccessRequest_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccessRequest"
    ADD CONSTRAINT "ProfileAccessRequest_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ProfileAccess ProfileAccess_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccess"
    ADD CONSTRAINT "ProfileAccess_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ProfileAccess ProfileAccess_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccess"
    ADD CONSTRAINT "ProfileAccess_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ProfileAccess ProfileAccess_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ProfileAccess"
    ADD CONSTRAINT "ProfileAccess_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Project Project_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Project"
    ADD CONSTRAINT "Project_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Project Project_clientUserId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Project"
    ADD CONSTRAINT "Project_clientUserId_fkey" FOREIGN KEY ("clientUserId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Project Project_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Project"
    ADD CONSTRAINT "Project_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Project Project_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Project"
    ADD CONSTRAINT "Project_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: PushSubscription PushSubscription_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."PushSubscription"
    ADD CONSTRAINT "PushSubscription_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Rating Rating_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Rating"
    ADD CONSTRAINT "Rating_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Rating Rating_shareLinkId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Rating"
    ADD CONSTRAINT "Rating_shareLinkId_fkey" FOREIGN KEY ("shareLinkId") REFERENCES public."ClientShareLink"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Rating Rating_staffId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Rating"
    ADD CONSTRAINT "Rating_staffId_fkey" FOREIGN KEY ("staffId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: Rating Rating_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Rating"
    ADD CONSTRAINT "Rating_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: Rating Rating_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Rating"
    ADD CONSTRAINT "Rating_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ReviewAsset ReviewAsset_currentVersionId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewAsset"
    ADD CONSTRAINT "ReviewAsset_currentVersionId_fkey" FOREIGN KEY ("currentVersionId") REFERENCES public."ReviewVersion"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ReviewAsset ReviewAsset_folderId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewAsset"
    ADD CONSTRAINT "ReviewAsset_folderId_fkey" FOREIGN KEY ("folderId") REFERENCES public."ReviewFolder"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ReviewComment ReviewComment_guestSessionId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewComment"
    ADD CONSTRAINT "ReviewComment_guestSessionId_fkey" FOREIGN KEY ("guestSessionId") REFERENCES public."GuestSession"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ReviewComment ReviewComment_parentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewComment"
    ADD CONSTRAINT "ReviewComment_parentId_fkey" FOREIGN KEY ("parentId") REFERENCES public."ReviewComment"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ReviewComment ReviewComment_versionId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewComment"
    ADD CONSTRAINT "ReviewComment_versionId_fkey" FOREIGN KEY ("versionId") REFERENCES public."ReviewVersion"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ReviewFolder ReviewFolder_parentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewFolder"
    ADD CONSTRAINT "ReviewFolder_parentId_fkey" FOREIGN KEY ("parentId") REFERENCES public."ReviewFolder"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ReviewVersion ReviewVersion_assetId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ReviewVersion"
    ADD CONSTRAINT "ReviewVersion_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES public."ReviewAsset"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ScheduleException ScheduleException_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ScheduleException ScheduleException_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ScheduleException ScheduleException_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleException"
    ADD CONSTRAINT "ScheduleException_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ScheduleRule ScheduleRule_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: ScheduleRule ScheduleRule_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ScheduleRule ScheduleRule_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ScheduleRule"
    ADD CONSTRAINT "ScheduleRule_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: Session Session_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Session"
    ADD CONSTRAINT "Session_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Session Session_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Session"
    ADD CONSTRAINT "Session_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: ShareLinkItem ShareLinkItem_assetId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ShareLinkItem"
    ADD CONSTRAINT "ShareLinkItem_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES public."ReviewAsset"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ShareLinkItem ShareLinkItem_folderId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ShareLinkItem"
    ADD CONSTRAINT "ShareLinkItem_folderId_fkey" FOREIGN KEY ("folderId") REFERENCES public."ReviewFolder"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: ShareLinkItem ShareLinkItem_shareLinkId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."ShareLinkItem"
    ADD CONSTRAINT "ShareLinkItem_shareLinkId_fkey" FOREIGN KEY ("shareLinkId") REFERENCES public."ShareLink"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: StudyPlaceProgress StudyPlaceProgress_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."StudyPlaceProgress"
    ADD CONSTRAINT "StudyPlaceProgress_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: StudyPlaceProgress StudyPlaceProgress_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."StudyPlaceProgress"
    ADD CONSTRAINT "StudyPlaceProgress_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TagCategory TagCategory_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TagCategory"
    ADD CONSTRAINT "TagCategory_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TagCategory TagCategory_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TagCategory"
    ADD CONSTRAINT "TagCategory_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TagCategory TagCategory_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TagCategory"
    ADD CONSTRAINT "TagCategory_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TaskCommentReaction TaskCommentReaction_commentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskCommentReaction"
    ADD CONSTRAINT "TaskCommentReaction_commentId_fkey" FOREIGN KEY ("commentId") REFERENCES public."TaskComment"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TaskComment TaskComment_parentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskComment"
    ADD CONSTRAINT "TaskComment_parentId_fkey" FOREIGN KEY ("parentId") REFERENCES public."TaskComment"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TaskComment TaskComment_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskComment"
    ADD CONSTRAINT "TaskComment_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TaskRawFootage TaskRawFootage_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskRawFootage"
    ADD CONSTRAINT "TaskRawFootage_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TaskTag TaskTag_tagCategoryId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskTag"
    ADD CONSTRAINT "TaskTag_tagCategoryId_fkey" FOREIGN KEY ("tagCategoryId") REFERENCES public."TagCategory"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: TaskTag TaskTag_taskId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."TaskTag"
    ADD CONSTRAINT "TaskTag_taskId_fkey" FOREIGN KEY ("taskId") REFERENCES public."Task"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Task Task_assignedAgencyId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_assignedAgencyId_fkey" FOREIGN KEY ("assignedAgencyId") REFERENCES public."Agency"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_assignedById_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_assignedById_fkey" FOREIGN KEY ("assignedById") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_assigneeId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_assigneeId_fkey" FOREIGN KEY ("assigneeId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_clientUserId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_clientUserId_fkey" FOREIGN KEY ("clientUserId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_invoiceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_invoiceId_fkey" FOREIGN KEY ("invoiceId") REFERENCES public."Invoice"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_projectId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_projectId_fkey" FOREIGN KEY ("projectId") REFERENCES public."Project"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Task Task_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Task"
    ADD CONSTRAINT "Task_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: UploadSession UploadSession_versionId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."UploadSession"
    ADD CONSTRAINT "UploadSession_versionId_fkey" FOREIGN KEY ("versionId") REFERENCES public."ReviewVersion"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: UserPresence UserPresence_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."UserPresence"
    ADD CONSTRAINT "UserPresence_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: User User_agencyId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."User"
    ADD CONSTRAINT "User_agencyId_fkey" FOREIGN KEY ("agencyId") REFERENCES public."Agency"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: User User_clientId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."User"
    ADD CONSTRAINT "User_clientId_fkey" FOREIGN KEY ("clientId") REFERENCES public."Client"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: User User_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."User"
    ADD CONSTRAINT "User_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: WikiPage WikiPage_authorId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WikiPage"
    ADD CONSTRAINT "WikiPage_authorId_fkey" FOREIGN KEY ("authorId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE RESTRICT;


--
-- Name: WikiPage WikiPage_parentId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WikiPage"
    ADD CONSTRAINT "WikiPage_parentId_fkey" FOREIGN KEY ("parentId") REFERENCES public."WikiPage"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: WikiPage WikiPage_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WikiPage"
    ADD CONSTRAINT "WikiPage_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: WorkspaceInvitation WorkspaceInvitation_invitedById_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceInvitation"
    ADD CONSTRAINT "WorkspaceInvitation_invitedById_fkey" FOREIGN KEY ("invitedById") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: WorkspaceInvitation WorkspaceInvitation_invitedUserId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceInvitation"
    ADD CONSTRAINT "WorkspaceInvitation_invitedUserId_fkey" FOREIGN KEY ("invitedUserId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: WorkspaceInvitation WorkspaceInvitation_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceInvitation"
    ADD CONSTRAINT "WorkspaceInvitation_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: WorkspaceMember WorkspaceMember_userId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceMember"
    ADD CONSTRAINT "WorkspaceMember_userId_fkey" FOREIGN KEY ("userId") REFERENCES public."User"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: WorkspaceMember WorkspaceMember_workspaceId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."WorkspaceMember"
    ADD CONSTRAINT "WorkspaceMember_workspaceId_fkey" FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id) ON UPDATE CASCADE ON DELETE CASCADE;


--
-- Name: Workspace Workspace_profileId_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public."Workspace"
    ADD CONSTRAINT "Workspace_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES public."Profile"(id) ON UPDATE CASCADE ON DELETE SET NULL;


--
-- Name: Agency; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Agency" ENABLE ROW LEVEL SECURITY;

--
-- Name: BillingProfile; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."BillingProfile" ENABLE ROW LEVEL SECURITY;

--
-- Name: Client; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Client" ENABLE ROW LEVEL SECURITY;

--
-- Name: Invoice; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Invoice" ENABLE ROW LEVEL SECURITY;

--
-- Name: InvoiceItem; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."InvoiceItem" ENABLE ROW LEVEL SECURITY;

--
-- Name: MonthlyBonus; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."MonthlyBonus" ENABLE ROW LEVEL SECURITY;

--
-- Name: Payroll; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Payroll" ENABLE ROW LEVEL SECURITY;

--
-- Name: PayrollLock; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."PayrollLock" ENABLE ROW LEVEL SECURITY;

--
-- Name: PerformanceMetric; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."PerformanceMetric" ENABLE ROW LEVEL SECURITY;

--
-- Name: Project; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Project" ENABLE ROW LEVEL SECURITY;

--
-- Name: Rating; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Rating" ENABLE ROW LEVEL SECURITY;

--
-- Name: Task; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Task" ENABLE ROW LEVEL SECURITY;

--
-- Name: User; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."User" ENABLE ROW LEVEL SECURITY;

--
-- Name: Workspace; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."Workspace" ENABLE ROW LEVEL SECURITY;

--
-- Name: WorkspaceMember; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public."WorkspaceMember" ENABLE ROW LEVEL SECURITY;

--
-- PostgreSQL database dump complete
--


