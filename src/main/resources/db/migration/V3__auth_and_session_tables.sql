-- Flyway migration V3: Auth & Session Management Tables update

ALTER TABLE public."Session" ADD COLUMN IF NOT EXISTS "refreshTokenHash" text;
ALTER TABLE public."Session" ADD COLUMN IF NOT EXISTS "clientType" text DEFAULT 'WEB' NOT NULL;
ALTER TABLE public."Session" ADD COLUMN IF NOT EXISTS "deviceInfo" text;
ALTER TABLE public."Session" ADD COLUMN IF NOT EXISTS "createdAt" timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL;
ALTER TABLE public."Session" ADD COLUMN IF NOT EXISTS "expiresAt" timestamp(3) without time zone;
ALTER TABLE public."Session" ADD COLUMN IF NOT EXISTS "revokedAt" timestamp(3) without time zone;

-- Indexing for fast Session lookup & token rotation
CREATE INDEX IF NOT EXISTS idx_session_user_id ON public."Session" ("userId");
CREATE INDEX IF NOT EXISTS idx_session_refresh_token_hash ON public."Session" ("refreshTokenHash");
CREATE INDEX IF NOT EXISTS idx_session_expires_revoked ON public."Session" ("expiresAt", "revokedAt");

-- Indexes for LoginAttempt
CREATE INDEX IF NOT EXISTS idx_login_attempt_email_ip ON public."LoginAttempt" ("emailTried", "ipAddress", "createdAt");

-- Indexes for PasswordResetOTP
CREATE INDEX IF NOT EXISTS idx_password_reset_otp_user ON public."PasswordResetOTP" ("userId", "expiresAt");

-- Indexes for EmailVerificationToken
CREATE INDEX IF NOT EXISTS idx_email_verification_token ON public."EmailVerificationToken" ("tokenHash");
