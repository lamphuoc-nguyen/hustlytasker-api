-- Seed RIÊNG của e2e — chạy SAU khi Flyway dựng xong schema, chỉ trên DB hustlytasker_e2e (docker-compose.e2e.yml).
-- KHÔNG BAO GIỜ chạy file này lên DB local/staging/prod: nó gắn id giá giả vào bảng Plan.
-- Chạy lại nhiều lần vẫn an toàn (UPDATE cố định + ON CONFLICT DO NOTHING).

-- 1) Id giá giả trên ba gói (V20). Webhook do e2e gửi mang `items[].price.id` như Paddle thật, và
--    SubscriptionLifecycleServiceImpl.applyPlanFromItems suy ra GÓI + SỐ GHẾ MUA THÊM từ chính các id này.
--    Phải khớp PRICE_IDS trong e2e/lib/paddle.mjs.
UPDATE "Plan" SET "paddlePriceIdMonth" = 'pri_e2e_studio_month', "paddlePriceIdYear" = 'pri_e2e_studio_year',
                  "paddleSeatPriceIdMonth" = 'pri_e2e_studio_seat_month', "paddleSeatPriceIdYear" = 'pri_e2e_studio_seat_year'
WHERE code = 'STUDIO';
UPDATE "Plan" SET "paddlePriceIdMonth" = 'pri_e2e_agency_month', "paddlePriceIdYear" = 'pri_e2e_agency_year',
                  "paddleSeatPriceIdMonth" = 'pri_e2e_agency_seat_month', "paddleSeatPriceIdYear" = 'pri_e2e_agency_seat_year'
WHERE code = 'AGENCY';
UPDATE "Plan" SET "paddlePriceIdMonth" = 'pri_e2e_scale_month', "paddlePriceIdYear" = 'pri_e2e_scale_year',
                  "paddleSeatPriceIdMonth" = 'pri_e2e_scale_seat_month', "paddleSeatPriceIdYear" = 'pri_e2e_scale_seat_year'
WHERE code = 'SCALE';

-- 2) Kho thành viên đã xác thực email, để mời vào workspace và đo trần ghế. Chủ tổ chức thì e2e ĐĂNG KÝ THẬT
--    qua API; thành viên thì seed, vì đăng ký bị giới hạn 5/giờ/IP mà trần ghế Studio cần nhiều người hơn thế.
--    Mật khẩu chung: E2e-Passw0rd!  (bcrypt cost 10 — BCryptPasswordEncoder đọc được mọi cost).
INSERT INTO "User" (id, username, email, password, "displayName", "emailVerified", "emailVerifiedAt",
                    "hasAcceptedTerms", "termsAcceptedAt", "createdAt", "updatedAt")
SELECT 'e2e-member-' || lpad(n::text, 2, '0'),
       'e2e_member_' || lpad(n::text, 2, '0'),
       'e2e.member' || lpad(n::text, 2, '0') || '@e2e.test',
       '$2a$10$TpD2OhNWZUjQc/brr7dzkulyEdEg8h4RxhPGVxg6kOsJ8WGkiv.e2',
       'E2E Member ' || lpad(n::text, 2, '0'),
       true, CURRENT_TIMESTAMP, true, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM generate_series(1, 20) AS n
ON CONFLICT DO NOTHING;

-- 3) Kho CHỦ TỔ CHỨC cho các luồng vòng đời (gia hạn, thu hỏng, đổi gói, huỷ, pool, code...). Ba luồng chính vẫn
--    đăng ký thật; các luồng còn lại cần mỗi luồng một chủ riêng (dùng thử 1 lần/người, checkout 10 lần/giờ/người)
--    mà đăng ký thật chỉ được 5 lần/giờ/IP.
INSERT INTO "User" (id, username, email, password, "displayName", "emailVerified", "emailVerifiedAt",
                    "hasAcceptedTerms", "termsAcceptedAt", "createdAt", "updatedAt")
SELECT 'e2e-owner-' || lpad(n::text, 2, '0'),
       'e2e_owner_' || lpad(n::text, 2, '0'),
       'e2e.owner' || lpad(n::text, 2, '0') || '@e2e.test',
       '$2a$10$TpD2OhNWZUjQc/brr7dzkulyEdEg8h4RxhPGVxg6kOsJ8WGkiv.e2',
       'E2E Owner ' || lpad(n::text, 2, '0'),
       true, CURRENT_TIMESTAMP, true, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM generate_series(1, 20) AS n
ON CONFLICT DO NOTHING;

-- 4) Quản trị hệ thống (UserRole.ADMIN) — phát gift code, cấp override Enterprise, xem giao dịch chưa khớp.
INSERT INTO "User" (id, username, email, password, "displayName", role, "emailVerified", "emailVerifiedAt",
                    "hasAcceptedTerms", "termsAcceptedAt", "createdAt", "updatedAt")
VALUES ('e2e-admin', 'e2e_admin', 'e2e.admin@e2e.test', '$2a$10$TpD2OhNWZUjQc/brr7dzkulyEdEg8h4RxhPGVxg6kOsJ8WGkiv.e2',
        'E2E Admin', 'ADMIN', true, CURRENT_TIMESTAMP, true, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
ON CONFLICT DO NOTHING;
