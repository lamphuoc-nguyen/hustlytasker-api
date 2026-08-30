-- =====================================================================================
-- PREFLIGHT CHECK -- chay tren NEON (production that) TRUOC khi cutover
-- =====================================================================================
-- Muc dich: tra loi TAT CA cau hoi chan trong NEON_DATA_MIGRATION_RUNBOOK.md bang MOT lan
-- chay, thay vi hoi roi rac roi ghep tay. Script nay CHI DOC -- khong INSERT/UPDATE/ALTER
-- bat cu thu gi, an toan chay tren production dang phuc vu nguoi dung.
--
-- Cach chay:
--   psql "<NEON_DIRECT_CONNECTION_STRING>" -f scripts/neon_preflight_check.sql > preflight_report.txt
--
-- Dung connection string DIRECT (khong qua pooler) -- xem runbook muc 2.
--
-- Danh sach bang/enum ky vong duoi day duoc TRICH TU DONG tu V1__baseline.sql ngay
-- 2026-08-25 (67 bang, 15 enum). Neu V1 doi, sinh lai script nay thay vi sua tay.
-- =====================================================================================

\echo ''
\echo '######## 1. NGUON QUAN LY SCHEMA -- Neon dang dung cong cu migration nao? ########'
-- Biet Prisma/Flyway/khong co gi quyet dinh cach baseline o runbook muc 1.4.
SELECT table_name AS "bang lich su migration tim thay"
FROM information_schema.tables
WHERE table_schema = 'public'
  AND (table_name ILIKE '%migration%' OR table_name ILIKE '%flyway%' OR table_name ILIKE '_prisma%');

\echo ''
\echo '######## 2. DOI CHIEU BANG -- phan loai (a)/(b)/(c) cua runbook muc 1.1 ########'
WITH expected(name) AS (VALUES
    ('Agency'),
    ('Attachment'),
    ('AuditLog'),
    ('BillingProfile'),
    ('BonusConfig'),
    ('Client'),
    ('ClientShareLink'),
    ('ClientTaskRequest'),
    ('CommentAttachment'),
    ('CommentReaction'),
    ('Contact'),
    ('DailyAvailability'),
    ('EmailVerificationToken'),
    ('ErrorDictionary'),
    ('ErrorLog'),
    ('Event'),
    ('GuestEmailVerification'),
    ('GuestSession'),
    ('GuestSubscription'),
    ('IntegrationToken'),
    ('Invoice'),
    ('InvoiceItem'),
    ('LoginAttempt'),
    ('MonthlyBonus'),
    ('MonthlyRank'),
    ('Notification'),
    ('NotificationPreference'),
    ('PasswordResetOTP'),
    ('Payment'),
    ('Payroll'),
    ('PayrollLock'),
    ('PerformanceMetric'),
    ('PriceTemplate'),
    ('PricingRule'),
    ('Profile'),
    ('ProfileAccess'),
    ('ProfileAccessRequest'),
    ('Project'),
    ('PushSubscription'),
    ('RateLimitBucket'),
    ('Rating'),
    ('ReviewActivity'),
    ('ReviewAsset'),
    ('ReviewComment'),
    ('ReviewFolder'),
    ('ReviewVersion'),
    ('ScheduleException'),
    ('ScheduleRule'),
    ('Session'),
    ('ShareLink'),
    ('ShareLinkItem'),
    ('StudyPlaceProgress'),
    ('TagCategory'),
    ('Task'),
    ('TaskComment'),
    ('TaskCommentReaction'),
    ('TaskCommentReadState'),
    ('TaskRawFootage'),
    ('TaskTag'),
    ('UploadSession'),
    ('User'),
    ('UserPresence'),
    ('WebhookEvent'),
    ('WikiPage'),
    ('Workspace'),
    ('WorkspaceInvitation'),
    ('WorkspaceMember')
),
actual AS (
    SELECT table_name AS name FROM information_schema.tables WHERE table_schema = 'public'
)
SELECT
    COALESCE(e.name, a.name) AS "bang",
    CASE
        WHEN e.name IS NOT NULL AND a.name IS NOT NULL THEN 'a/b - CO tren Neon, phai so cot'
        WHEN e.name IS NOT NULL AND a.name IS NULL     THEN 'c - THIEU tren Neon, phai tao moi rong'
        ELSE 'THUA - Neon co, V1 khong co (du lieu se bi bo lai)'
    END AS "phan loai"
FROM expected e
FULL OUTER JOIN actual a ON a.name = e.name
WHERE e.name IS NULL OR a.name IS NULL
ORDER BY 2, 1;

\echo ''
\echo '--- Tong ket so luong ---'
WITH expected(name) AS (VALUES
    ('Agency'),
    ('Attachment'),
    ('AuditLog'),
    ('BillingProfile'),
    ('BonusConfig'),
    ('Client'),
    ('ClientShareLink'),
    ('ClientTaskRequest'),
    ('CommentAttachment'),
    ('CommentReaction'),
    ('Contact'),
    ('DailyAvailability'),
    ('EmailVerificationToken'),
    ('ErrorDictionary'),
    ('ErrorLog'),
    ('Event'),
    ('GuestEmailVerification'),
    ('GuestSession'),
    ('GuestSubscription'),
    ('IntegrationToken'),
    ('Invoice'),
    ('InvoiceItem'),
    ('LoginAttempt'),
    ('MonthlyBonus'),
    ('MonthlyRank'),
    ('Notification'),
    ('NotificationPreference'),
    ('PasswordResetOTP'),
    ('Payment'),
    ('Payroll'),
    ('PayrollLock'),
    ('PerformanceMetric'),
    ('PriceTemplate'),
    ('PricingRule'),
    ('Profile'),
    ('ProfileAccess'),
    ('ProfileAccessRequest'),
    ('Project'),
    ('PushSubscription'),
    ('RateLimitBucket'),
    ('Rating'),
    ('ReviewActivity'),
    ('ReviewAsset'),
    ('ReviewComment'),
    ('ReviewFolder'),
    ('ReviewVersion'),
    ('ScheduleException'),
    ('ScheduleRule'),
    ('Session'),
    ('ShareLink'),
    ('ShareLinkItem'),
    ('StudyPlaceProgress'),
    ('TagCategory'),
    ('Task'),
    ('TaskComment'),
    ('TaskCommentReaction'),
    ('TaskCommentReadState'),
    ('TaskRawFootage'),
    ('TaskTag'),
    ('UploadSession'),
    ('User'),
    ('UserPresence'),
    ('WebhookEvent'),
    ('WikiPage'),
    ('Workspace'),
    ('WorkspaceInvitation'),
    ('WorkspaceMember')
),
actual AS (
    SELECT table_name AS name FROM information_schema.tables WHERE table_schema = 'public'
)
SELECT
    (SELECT count(*) FROM expected)                                    AS "V1 ky vong",
    (SELECT count(*) FROM actual)                                      AS "Neon dang co",
    (SELECT count(*) FROM expected e JOIN actual a ON a.name = e.name) AS "khop ten",
    (SELECT count(*) FROM expected e LEFT JOIN actual a ON a.name = e.name
        WHERE a.name IS NULL)                                          AS "THIEU (nhom c)";

\echo ''
\echo '######## 3. DOI CHIEU ENUM ########'
WITH expected(name) AS (VALUES
    ('ClaimSource'),
    ('ClientRequestStatus'),
    ('ClientTier'),
    ('CommentVisibility'),
    ('ContactStatus'),
    ('InvoiceStatus'),
    ('InvoiceTaskStatus'),
    ('NotificationType'),
    ('ProfileRole'),
    ('RawFootageDisplayType'),
    ('ReviewMediaKind'),
    ('ReviewPipelineStatus'),
    ('ReviewState'),
    ('ScheduleExceptionType'),
    ('UserRole')
)
SELECT e.name AS "enum", CASE WHEN t.typname IS NULL THEN 'THIEU' ELSE 'co' END AS "trang thai"
FROM expected e
LEFT JOIN pg_type t ON t.typname = e.name
ORDER BY 2 DESC, 1;

\echo ''
\echo '--- NotificationType: gia tri Neon co ma V1 KHONG co (se mat khi map sang he moi) ---'
SELECT e.enumlabel AS "gia tri la tren Neon"
FROM pg_enum e
JOIN pg_type t ON t.oid = e.enumtypid
WHERE t.typname = 'NotificationType'
  AND e.enumlabel NOT IN (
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

\echo ''
\echo '######## 4. RUI RO V4 (CAO NHAT) -- ten workspace trung nhau ########'
\echo '--- Co dong nao => V4 SE THAT BAI, chan luon V5/V6/V7. Phai xu ly TRUOC khi cutover. ---'
SELECT "profileId", name, count(*) AS "so ban trung"
FROM "Workspace"
WHERE status = 'ACTIVE'
GROUP BY "profileId", name
HAVING count(*) > 1
ORDER BY 3 DESC;

\echo ''
\echo '######## 5. RUI RO V7 -- Task.status ngoai 15 gia tri da biet ########'
SELECT status AS "status", count(*) AS n,
       CASE WHEN status IN (
            'Đang đợi giao','Nhận task','Đang thực hiện','Revision','Quá hạn','Hoàn tất',
            'Đã huỷ','Đã hủy','Đã nhận task',
            'Đã nộp video (nội bộ)','Đang sửa feedback (nội bộ)','Đã sửa feedback (nội bộ)',
            'Đã gửi video (khách)','Đã nhận feedback (khách)','Đã sửa feedback (khách)'
       ) THEN 'da biet' ELSE 'LA -- phai co quyet dinh truoc khi cutover' END AS "doi chieu catalog"
FROM "Task"
GROUP BY status
ORDER BY 3, 2 DESC;

\echo ''
\echo '######## 6. RUI RO V2 -- User.updatedAt ########'
\echo '--- V2 backfill tu createdAt. Neu createdAt cung NULL thi backfill de lai NULL => SET NOT NULL that bai. ---'
SELECT
    count(*) FILTER (WHERE "createdAt" IS NULL) AS "createdAt NULL (chan V2)",
    count(*)                                    AS "tong User"
FROM "User";

\echo ''
\echo '######## 7. RUI RO V3 -- cot tren cac bang auth ########'
\echo '--- V3 dung ADD COLUMN IF NOT EXISTS nen an toan, NHUNG neu cot da co voi KIEU KHAC thi lech am tham. ---'
SELECT table_name AS "bang", column_name AS "cot", data_type AS "kieu", is_nullable AS "null?"
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name IN ('Session','LoginAttempt','PasswordResetOTP','EmailVerificationToken')
ORDER BY table_name, ordinal_position;

\echo ''
\echo '######## 8. SO DONG CAC BANG CHINH -- moc doi chieu sau restore (runbook Buoc 7) ########'
\echo '--- Luu lai output nay. Sau restore chay y het tren DB dich, so phai KHOP TUYET DOI. ---'
SELECT 'Task' AS "bang", count(*) AS n FROM "Task"
UNION ALL SELECT 'User', count(*) FROM "User"
UNION ALL SELECT 'Workspace', count(*) FROM "Workspace"
UNION ALL SELECT 'Profile', count(*) FROM "Profile"
UNION ALL SELECT 'WorkspaceMember', count(*) FROM "WorkspaceMember"
UNION ALL SELECT 'Client', count(*) FROM "Client"
UNION ALL SELECT 'Project', count(*) FROM "Project"
UNION ALL SELECT 'ReviewAsset', count(*) FROM "ReviewAsset"
UNION ALL SELECT 'ReviewVersion', count(*) FROM "ReviewVersion"
UNION ALL SELECT 'ReviewComment', count(*) FROM "ReviewComment"
UNION ALL SELECT 'ShareLink', count(*) FROM "ShareLink"
UNION ALL SELECT 'Notification', count(*) FROM "Notification"
UNION ALL SELECT 'Invoice', count(*) FROM "Invoice"
UNION ALL SELECT 'Payroll', count(*) FROM "Payroll"
UNION ALL SELECT 'MonthlyRank', count(*) FROM "MonthlyRank"
UNION ALL SELECT 'MonthlyBonus', count(*) FROM "MonthlyBonus"
UNION ALL SELECT 'PayrollLock', count(*) FROM "PayrollLock"
UNION ALL SELECT 'BonusConfig', count(*) FROM "BonusConfig"
UNION ALL SELECT 'ErrorLog', count(*) FROM "ErrorLog"
ORDER BY 2 DESC;

\echo ''
\echo '######## 9. TOAN VEN THAM CHIEU -- FK mo coi se vo khi he moi doc ########'
\echo '--- He Next.js/Prisma co the da cho phep quan he long hon schema Spring ky vong. ---'
SELECT 'Task.assigneeId -> User' AS "quan he", count(*) AS "mo coi"
FROM "Task" t WHERE t."assigneeId" IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM "User" u WHERE u.id = t."assigneeId")
UNION ALL
SELECT 'Task.workspaceId -> Workspace', count(*)
FROM "Task" t WHERE t."workspaceId" IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM "Workspace" w WHERE w.id = t."workspaceId")
UNION ALL
SELECT 'Workspace.profileId -> Profile', count(*)
FROM "Workspace" w WHERE w."profileId" IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM "Profile" p WHERE p.id = w."profileId")
UNION ALL
SELECT 'ReviewVersion.assetId -> ReviewAsset', count(*)
FROM "ReviewVersion" v WHERE v."assetId" IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM "ReviewAsset" a WHERE a.id = v."assetId");

\echo ''
\echo '######## 10. MonthlyRank.rank -- HAI GUARD SE TU BAT NGAY SAU RESTORE ########'
\echo '--- assignTask (F04 C1) va claim (F05 A8) TU CHOI moi assignee co rank = D.  ---'
\echo '--- He Spring hom nay khong co dong MonthlyRank nao nen 2 guard do dang chet. ---'
\echo '--- Restore xong la chung SONG LAI ngay, tren du lieu cu, khong ai bam nut gi. ---'
\echo '--- Moi dong D duoi day = 1 editor KHONG THE duoc giao viec trong workspace do. ---'
SELECT rank AS "rank", count(*) AS "so dong"
FROM "MonthlyRank"
GROUP BY rank
ORDER BY 2 DESC;

\echo ''
\echo '--- 10b. So nguoi that su bi chan: rank moi nhat theo tung (userId, workspaceId). ---'
\echo '--- Neu ket qua nay TRUNG voi 10 o tren thi moi cap chi co dung 1 dong rank.     ---'
SELECT latest.rank AS "rank", count(*) AS "so nguoi bi anh huong"
FROM (
    SELECT DISTINCT ON ("userId", "workspaceId") "userId", "workspaceId", rank
    FROM "MonthlyRank"
    ORDER BY "userId", "workspaceId", year DESC, month DESC
) latest
GROUP BY latest.rank
ORDER BY 2 DESC;

\echo ''
\echo '--- 10c. Ai bi chan, o workspace nao -- de quyet dinh giu / xoa / trung hoa. ---'
SELECT latest."userId", u.username, latest."workspaceId", w.name AS "workspace"
FROM (
    SELECT DISTINCT ON ("userId", "workspaceId") "userId", "workspaceId", rank
    FROM "MonthlyRank"
    ORDER BY "userId", "workspaceId", year DESC, month DESC
) latest
LEFT JOIN "User" u ON u.id = latest."userId"
LEFT JOIN "Workspace" w ON w.id = latest."workspaceId"
WHERE latest.rank = 'D';

\echo ''
\echo '######## HET -- doc ky muc 4, 5 va 10 truoc tien, do la 3 cho chan cutover ########'
