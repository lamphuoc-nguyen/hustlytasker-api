-- Bố cục panel widget của trang Dashboard, lưu theo TÀI KHOẢN. Trước bảng này thứ tự / bật-tắt / cỡ widget chỉ nằm
-- trong localStorage: một trình duyệt, dùng chung cho mọi tài khoản đăng nhập trên đó, và mất khi đổi máy.
--
-- Một dòng cho mỗi user ("userId" là khoá chính). Không có dòng nghĩa là user chưa từng kéo/đổi widget nào — giao
-- diện dùng bố cục mặc định. "widgets" là mảng id widget ĐANG BẬT theo đúng thứ tự hiển thị; "sizePresets" là map
-- id → "compact" | "expanded" ("comfortable" là mặc định nên không lưu). Danh mục widget sống ở frontend, DB không
-- giữ bảng tra nào: backend chỉ kiểm định dạng id.
CREATE TABLE "UserDashboardLayout"
(
    "userId"      text                                                     NOT NULL,
    widgets       jsonb                                                    NOT NULL,
    "sizePresets" jsonb                          DEFAULT '{}'::jsonb       NOT NULL,
    "createdAt"   timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt"   timestamp(3) without time zone,
    CONSTRAINT "UserDashboardLayout_pkey" PRIMARY KEY ("userId"),
    -- Xoá user thì bố cục của họ đi theo — không ai khác đọc bảng này.
    CONSTRAINT "UserDashboardLayout_userId_fkey" FOREIGN KEY ("userId")
        REFERENCES "User" (id) ON UPDATE CASCADE ON DELETE CASCADE
);
