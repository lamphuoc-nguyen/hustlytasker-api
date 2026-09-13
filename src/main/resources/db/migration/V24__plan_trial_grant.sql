-- AF A1.7 (OPEN_ITEMS N43 (4), Q-AF-5 = (a) chốt 2026-09-13): dùng thử 14 ngày là "một lần cho mỗi NGƯỜI" (user OWNER bấm
-- startTrial), không phải mỗi profile — trước bảng này tạo profile mới là có 14 ngày mới, không giới hạn.
--
-- Một dòng cho mỗi user đã từng bấm dùng thử; "userId" là khoá chính nên hai request song song của cùng người thì đúng một
-- INSERT thắng (SubscriptionServiceImpl đổi vi phạm PK thành BILLING_TRIAL_ALREADY_USED). "profileId"/"subscriptionId" chỉ để
-- tra cứu — CỐ Ý không có khoá ngoại: cascade xoá Profile/PlanSubscription mà kéo dòng này đi là mở lại đúng lỗ đang đóng
-- (xoá profile ⇒ trial mới). Khoá ngoại duy nhất là "User": tài khoản bị xoá cứng thì lịch sử dùng thử đi theo.
CREATE TABLE "PlanTrialGrant"
(
    "userId"         text                                                     NOT NULL,
    "profileId"      text                                                     NOT NULL,
    "subscriptionId" text                                                     NOT NULL,
    "grantedAt"      timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "PlanTrialGrant_pkey" PRIMARY KEY ("userId"),
    CONSTRAINT "PlanTrialGrant_userId_fkey" FOREIGN KEY ("userId")
        REFERENCES public."User" (id) ON UPDATE CASCADE ON DELETE CASCADE
);

CREATE INDEX "PlanTrialGrant_profileId_idx" ON "PlanTrialGrant" USING btree ("profileId");
