package xyz.hustlytasker.common.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {
    // Lỗi hệ thống chung (Common Errors)
    SUCCESS(200, "Thành công", HttpStatus.OK),
    BAD_REQUEST(400, "Yêu cầu không hợp lệ", HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(401, "Chưa xác thực", HttpStatus.UNAUTHORIZED),
    FORBIDDEN(403, "Không có quyền truy cập", HttpStatus.FORBIDDEN),
    NOT_FOUND(404, "Không tìm thấy tài nguyên", HttpStatus.NOT_FOUND),
    // N75: lỗi giao thức của client — trước đây rơi xuống backstop thành 500 (GlobalExceptionHandler).
    METHOD_NOT_ALLOWED(405, "Phương thức HTTP không được hỗ trợ cho đường dẫn này", HttpStatus.METHOD_NOT_ALLOWED),
    UNSUPPORTED_MEDIA_TYPE(415, "Kiểu nội dung (Content-Type) không được hỗ trợ", HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    TOO_MANY_REQUESTS(429, "Thao tác quá nhiều lần, vui lòng thử lại sau", HttpStatus.TOO_MANY_REQUESTS),
    INTERNAL_SERVER_ERROR(500, "Lỗi hệ thống không xác định", HttpStatus.INTERNAL_SERVER_ERROR),

    // Lỗi nghiệp vụ (Business Errors) - Bắt đầu từ 1000
    USER_NOT_FOUND(1001, "Tài khoản không tồn tại", HttpStatus.NOT_FOUND),
    USER_ALREADY_EXISTS(1002, "Tài khoản đã tồn tại trong hệ thống", HttpStatus.BAD_REQUEST),
    INVALID_CREDENTIALS(1003, "Email/tên đăng nhập hoặc mật khẩu không chính xác", HttpStatus.UNAUTHORIZED),
    // Không dùng cho response client thông thường (tránh lộ oracle qua login) —
    // dành riêng cho các endpoint admin/nội bộ cần biết lý do khoá cụ thể.
    ACCOUNT_LOCKED(1004, "Tài khoản bị tạm khóa do nhập sai nhiều lần. Vui lòng thử lại sau 15 phút.", HttpStatus.FORBIDDEN),
    INVALID_TOKEN(1005, "Phiên đăng nhập không hợp lệ hoặc đã hết hạn", HttpStatus.UNAUTHORIZED),
    EXPIRED_TOKEN(1006, "Mã xác thực đã hết hạn", HttpStatus.BAD_REQUEST),
    INVALID_OTP(1007, "Mã OTP không chính xác hoặc đã bị hủy", HttpStatus.BAD_REQUEST),
    PASSWORD_POLICY_VIOLATION(1008, "Mật khẩu không đáp ứng yêu cầu an toàn", HttpStatus.BAD_REQUEST),
    EMAIL_NOT_VERIFIED(1009, "Email chưa được xác thực", HttpStatus.FORBIDDEN),
    PASSWORD_ALREADY_USED(1010, "Mật khẩu mới không được trùng với mật khẩu hiện tại", HttpStatus.BAD_REQUEST),

    // Lỗi Profile/Workspace (F02) - Bắt đầu từ 1100
    // Dùng chung 1 mã cho cả 2 trường hợp "không tồn tại" và "không có quyền truy cập"
    // để tránh lộ thông tin qua status code/message khác nhau (chặn dò UUID).
    PROFILE_NOT_FOUND(1101, "Profile không tồn tại", HttpStatus.NOT_FOUND),
    // Cũng dùng chung cho cả 2 trường hợp "không có ProfileAccess" và "profileId không tồn tại".
    PROFILE_ACCESS_DENIED(1102, "Không có quyền truy cập Profile này", HttpStatus.FORBIDDEN),
    // Dùng chung cho "không phải thành viên Workspace" và "role không đủ" — không tiết lộ Workspace có tồn tại hay không.
    WORKSPACE_ACCESS_DENIED(1103, "Không có quyền truy cập Workspace này", HttpStatus.FORBIDDEN),
    // Lỗi nghiệp vụ rõ ràng (không phải IDOR) — user đã được xác nhận có quyền OWNER trên Workspace tồn tại thật.
    WORKSPACE_NOT_SOFT_DELETED(1104, "Workspace hiện không ở trạng thái đã xoá", HttpStatus.BAD_REQUEST),
    WORKSPACE_RESTORE_WINDOW_EXPIRED(1105, "Đã quá thời hạn khôi phục Workspace (30 ngày)", HttpStatus.BAD_REQUEST),
    // 1106 (Roll over) retired in round E (owner decision 2026-10-13): never reuse the number (ErrorCodeRetiredNumbersTest).
    WORKSPACE_ALREADY_EXISTS(1107, "Workspace đã tồn tại", HttpStatus.BAD_REQUEST),
    WORKSPACE_LIMIT_REACHED(1108, "Bạn đã đạt giới hạn 50 thư mục", HttpStatus.BAD_REQUEST),

    // Lỗi Membership & Invite (F03 Giai đoạn B) - Bắt đầu từ 1109
    // B2 bước 2: business info hợp lệ để lộ cho ADMIN đã có quyền truy cập Workspace (không phải IDOR).
    WORKSPACE_NOT_ACTIVE(1109, "Workspace hiện không ở trạng thái hoạt động", HttpStatus.BAD_REQUEST),
    WORKSPACE_ALREADY_MEMBER(1110, "Người dùng đã là thành viên của Workspace này", HttpStatus.BAD_REQUEST),
    // Backstop cho race check-then-write (B2 bước 9) — cả 2 request cùng lúc nhận lỗi generic như nhau.
    INVITATION_RACE_CONFLICT(1111, "Có thao tác khác vừa xử lý lời mời này, vui lòng thử lại", HttpStatus.CONFLICT),
    // Dùng chung cho "invitationId không tồn tại" và "invitation thuộc workspace khác" (B3) — tránh lộ IDOR.
    INVITATION_NOT_FOUND(1112, "Lời mời không tồn tại", HttpStatus.NOT_FOUND),

    // Lỗi Giai đoạn C (chấp nhận/từ chối lời mời) - tiếp số từ 1112.
    // C1 bước 3: status != PENDING (đã ACCEPTED/DECLINED/REVOKED) — business info hợp lệ để lộ cho
    // chính chủ lời mời (đã probe-pattern xác nhận là của họ ở bước 2), không phải oracle.
    INVITATION_ALREADY_PROCESSED(1113, "Lời mời đã được xử lý trước đó", HttpStatus.BAD_REQUEST),
    // C1 bước 3 (F0 lazy-check): expiresAt đã qua nhưng status DB vẫn PENDING — lazy-write EXPIRED
    // ngay trong transaction này trước khi trả lỗi.
    INVITATION_EXPIRED(1114, "Lời mời đã hết hạn", HttpStatus.BAD_REQUEST),
    // C1 bước 5: target hiện đang là CLIENT của Profile — không cho accept vào vai trò staff.
    INVITATION_TARGET_IS_CLIENT(1115, "Không thể chấp nhận lời mời khi đang là CLIENT của Profile này", HttpStatus.BAD_REQUEST),

    // Lỗi Giai đoạn D (quản lý thành viên Workspace) - tiếp số từ 1115.
    // D3: chặn hạ role/remove/leave khi target là OWNER duy nhất còn lại của Workspace.
    WORKSPACE_LAST_OWNER(1116, "Không thể thực hiện vì đây là OWNER duy nhất còn lại của Workspace", HttpStatus.BAD_REQUEST),
    // D1/D2: caller đã được xác nhận ADMIN+ của Workspace tồn tại thật (verifyAccess) — targetUserId
    // không phải member chỉ là lỗi nghiệp vụ rõ ràng (caller đã xem được roster qua D2/F02 getMembers),
    // không phải IDOR trên chính Workspace.
    WORKSPACE_MEMBER_NOT_FOUND(1117, "Người dùng này không phải thành viên của Workspace", HttpStatus.NOT_FOUND),

    // Lỗi Giai đoạn E (cross-team access) - tiếp số từ 1117.
    // E1 bước 2 (app-level check) và bước 4 (DB race backstop, DataIntegrityViolationException trên
    // unique constraint ProfileAccessRequest_userId_targetProfileId_key) — cùng 1 mã cho cả 2 điểm phát hiện.
    CROSS_TEAM_REQUEST_DUPLICATE(1118, "Đã có yêu cầu cross-team đang chờ duyệt cho Profile này", HttpStatus.BAD_REQUEST),
    CROSS_TEAM_REQUEST_LIMIT_REACHED(1119, "Đã đạt giới hạn 5 yêu cầu cross-team đang chờ duyệt", HttpStatus.BAD_REQUEST),
    // Dùng chung cho nhiều điểm guard của Giai đoạn E (cùng nguyên tắc IDOR-generic C5/D-phase):
    // E1 caller không phải OWNER/ADMIN ở bất kỳ Profile nào (không đủ điều kiện gửi yêu cầu);
    // E2/E3 requestId không tồn tại VÀ requestId tồn tại nhưng approver không phải OWNER/ADMIN của
    // targetProfileId — cả 2 trường hợp phải cùng 1 response để chặn dò UUID requestId (G6).
    CROSS_TEAM_ACCESS_DENIED(1120, "Không có quyền thực hiện thao tác cross-team này", HttpStatus.FORBIDDEN),
    // E2/E3 bước status check: request đã APPROVED/REJECTED trước đó — business info hợp lệ để lộ cho
    // approver (đã xác nhận có quyền duyệt request thật ở bước trên), không phải oracle.
    CROSS_TEAM_REQUEST_ALREADY_PROCESSED(1121, "Yêu cầu cross-team đã được xử lý trước đó", HttpStatus.BAD_REQUEST),
    // E4: caller đã được xác nhận ADMIN+ của Profile tồn tại thật (verifyAccess) — targetUserId không
    // có ProfileAccess chỉ là lỗi nghiệp vụ rõ ràng, không phải IDOR trên chính Profile (cùng lý do D1/D2).
    PROFILE_MEMBER_NOT_FOUND(1122, "Người dùng này không có quyền truy cập Profile", HttpStatus.NOT_FOUND),
    // Agency invites (V109): the agency twin of WORKSPACE_ALREADY_MEMBER (1110).
    PROFILE_ALREADY_MEMBER(1637, "Người dùng đã thuộc Agency này", HttpStatus.BAD_REQUEST),

    // Fix code review F02/F03 - tiếp số từ 1122.
    // F03-2: đối xứng với WORKSPACE_LAST_OWNER (1116) nhưng ở cấp Profile — chặn E4 xoá ProfileAccess
    // của OWNER cuối cùng, vì không có endpoint nào đổi ProfileRole nên đó là trạng thái không thể
    // phục hồi qua API (chỉ sửa được tay trong DB).
    PROFILE_LAST_OWNER(1123, "Không thể thực hiện vì đây là OWNER duy nhất còn lại của Profile", HttpStatus.BAD_REQUEST),
    // F03-2: caller đã được xác nhận ADMIN+ của Profile tồn tại thật, nhưng target có quyền CAO HƠN
    // caller (điển hình: ADMIN thao tác lên OWNER) — business info hợp lệ để lộ, không phải IDOR.
    PROFILE_TARGET_OUTRANKS_CALLER(1124, "Không thể thao tác lên thành viên có quyền cao hơn bạn", HttpStatus.FORBIDDEN),

    // Lỗi Task lifecycle (F04) - tiếp số từ 1124, đúng A11 checklist F04.
    // Dùng chung cho "taskId không tồn tại" và "task thuộc workspace khác" — cùng nguyên tắc
    // IDOR-generic C5/D-phase của F02/F03.
    TASK_NOT_FOUND(1125, "Task không tồn tại", HttpStatus.NOT_FOUND),
    // Dùng chung cho "không phải member Workspace" và "role không đủ" trên task đã xác nhận tồn tại.
    TASK_ACCESS_DENIED(1126, "Không có quyền truy cập Task này", HttpStatus.FORBIDDEN),
    // A2/D1 bước 1: status không nằm trong TaskStatusCatalog.VALID (kể cả giá trị legacy đọc được
    // nhưng không được phép ghi mới).
    TASK_INVALID_STATUS(1127, "Trạng thái task không hợp lệ", HttpStatus.BAD_REQUEST),
    // A4: CAS UPDATE ... WHERE id=? AND version=? trả 0 row — task đã bị sửa bởi request khác.
    TASK_VERSION_CONFLICT(1128, "Task đã bị thay đổi bởi thao tác khác, vui lòng tải lại", HttpStatus.CONFLICT),
    // D1 bước 2 (message #36): non-admin chỉ được sửa status của task đang giao cho chính mình.
    TASK_NOT_ASSIGNEE(1129, "Bạn không phải người được giao Task này", HttpStatus.FORBIDDEN),
    // D1 bước 3 (message #37, guard H3 + HT-016): non-admin không được đổi sang status terminal
    // hoặc client-facing.
    TASK_ADMIN_ONLY_STATUS(1130, "Chỉ admin được chuyển Task sang trạng thái này", HttpStatus.FORBIDDEN),
    // B1/C1: assigneeId được chỉ định không phải thành viên của Workspace.
    TASK_ASSIGNEE_NOT_IN_WORKSPACE(1131, "Người được giao không thuộc Workspace này", HttpStatus.BAD_REQUEST),
    // 1132 (rank D guard) retired in round E (owner decision 2026-10-13): never reuse the number (ErrorCodeRetiredNumbersTest).
    // A5/B1 (message #6): clientId không thuộc đúng profile hoặc không tồn tại trong module client.
    TASK_CLIENT_INVALID(1133, "Client không hợp lệ", HttpStatus.BAD_REQUEST),
    // B2: 1 row trong batch không hợp lệ (thiếu title, giá âm, type sai...) — dùng khi skipInvalid=false
    // (cả batch fail) hoặc để ghi lý do vào TaskBatchResultResponse.skipped khi skipInvalid=true.
    TASK_BATCH_ROW_INVALID(1134, "Row không hợp lệ trong batch", HttpStatus.BAD_REQUEST),
    // E3 (restoreCancelledTask): task nguồn không ở trạng thái "Đã huỷ", không thể khôi phục.
    TASK_NOT_CANCELLED(1135, "Task hiện không ở trạng thái đã huỷ", HttpStatus.BAD_REQUEST),
    // Spec v2 R4 (W1-B): task chưa có người nhận chỉ ở "Đang đợi giao" (hoặc bị huỷ) — đổi sang trạng thái làm việc/duyệt
    // mà không ai nhận là lương của nó rơi khỏi mọi tổng. Giao người trước, rồi mới đổi trạng thái.
    TASK_ASSIGNEE_REQUIRED(1530, "Task chưa có người nhận — giao task trước khi đổi trạng thái", HttpStatus.BAD_REQUEST),
    // Spec v2 R9 + §4 "Đã hủy: giữ người nhận để khôi phục" (W1-B): task đã huỷ/lưu trữ không được giao, thu hồi hay đi
    // tiếp vào vòng duyệt — khôi phục (restore) trước. Giao/thu hồi nó từng để lại row lưu trữ không còn đường khôi phục.
    TASK_ARCHIVED(1531, "Task đã huỷ — khôi phục task trước khi thao tác", HttpStatus.CONFLICT),
    // ---- Status automation v2 W4 (spec §10, R1/R6, T4): manual moves and guided buttons — TaskTransitionGuard. 1540-1549.
    // T4 on: an editor's free status change (menu, drag, MCP) is refused; Start / Submit / Confirm fix done still work.
    TASK_STATUS_LOCKED_FOR_EDITORS(1540, "Agency đã khoá đổi trạng thái cho editor — dùng nút Bắt đầu, Nộp bài hoặc Xác nhận đã sửa", HttpStatus.FORBIDDEN),
    // §9.2: once Quá hạn, the manager decides where the task goes next — an editor can't move it out (nor submit from it).
    TASK_OVERDUE_MANAGER_DECIDES(1541, "Task đã Quá hạn — quản lý sẽ quyết định bước tiếp theo", HttpStatus.FORBIDDEN),
    // E1: an editor who never pressed Start can't put the task into review — Start first (Nhận task → Đang thực hiện).
    TASK_START_REQUIRED(1542, "Bấm Bắt đầu trước khi nộp bài", HttpStatus.CONFLICT),
    // V3/V6: A3 → A4 by the editor is "Confirm fix done" (it resolves the open notes and tells the manager), not a free move.
    TASK_CONFIRM_FIX_REQUIRED(1543, "Dùng nút Xác nhận đã sửa để báo đã sửa xong feedback", HttpStatus.CONFLICT),
    // §9.4 / R5: A5/A6/A7 by hand only on a task whose client link is already live — otherwise send it with Approve & send,
    // which creates the link and the "awaiting client" mark (a status written alone shows the client nothing).
    TASK_CLIENT_REVIEW_SEND_REQUIRED(1544, "Đưa task vào vòng khách bằng nút Duyệt và gửi khách trên trang review", HttpStatus.CONFLICT),
    // R1: a closed task reopens only by an admin's explicit action on that task (status menu, restore) — never in bulk or by AI.
    TASK_REOPEN_EXPLICIT_ONLY(1545, "Task đã đóng chỉ mở lại được bằng thao tác của admin trên chính task đó", HttpStatus.CONFLICT),
    TASK_START_NOT_ALLOWED(1546, "Chỉ bắt đầu được task đang ở Nhận task", HttpStatus.CONFLICT),
    TASK_SUBMIT_NOT_ALLOWED(1547, "Chỉ nộp bài được từ Đang thực hiện, Revision hoặc Đã sửa feedback (nội bộ)", HttpStatus.CONFLICT),
    // QA S3B-003: a hand-in needs something to review — an uploaded cut (a frozen revision for a document) or a delivery link.
    // Raw footage and the delivery folder are the task's inputs/outputs folders, not the editor's submission. Every path that
    // puts the task's own editor into A2: the Submit button, the status menu, a drag, MCP.
    TASK_SUBMISSION_REQUIRED(1549, "Task chưa có gì để duyệt — tải video lên (hoặc chốt một phiên bản cho tài liệu) hoặc thêm link nộp trước khi nộp duyệt", HttpStatus.CONFLICT),
    // R1/R6: giao hay thu hồi task đã Hoàn tất là mở lại nó (về Nhận task / Đang đợi giao) và gỡ người được trả lương — mở lại
    // task bằng menu trạng thái trước (thao tác tường minh của admin), rồi mới giao lại. Mọi đường: giao lẻ, hàng loạt, MCP.
    TASK_COMPLETED_REOPEN_FIRST(1548, "Task đã Hoàn tất — mở lại task (đổi trạng thái) trước khi giao hoặc thu hồi", HttpStatus.CONFLICT),
    // ---- Start gate (V107, owner decisions 2026-10-28, QA-OUTPUT/start-gate/CONTRACT.md): 1550. The contract calls it
    // TASK_START_REQUIRED; that Java name is already 1542 (Submit before Start), so the constant is ..._TO_VIEW — only the
    // number goes on the wire. The switch "requireStartToView" is on and the caller is the task's assigned editor who has not
    // pressed Start: every content endpoint of the task answers this (task.util.StartGate). The web shows "Press Start to
    // open this task."
    TASK_START_REQUIRED_TO_VIEW(1550, "Bấm Bắt đầu để mở nội dung task này", HttpStatus.FORBIDDEN),
    // ---- Status automation v2 W3-A (spec §9.4, R5, AC19): sending to the client. 1560-1569.
    // AC19: two managers pressed send together — the other one already sent it (or the task is already with the client).
    REVIEW_TASK_ALREADY_SENT(1560, "Task vừa được gửi khách — tải lại để xem link khách", HttpStatus.CONFLICT),
    // R5: "Copy client link" never mints a link — a task that was not sent (or a cut that is not on its link) goes through
    // Approve & send first.
    REVIEW_CLIENT_LINK_SEND_FIRST(1561, "Bản này chưa được gửi khách — bấm Duyệt và gửi khách trước khi sao chép link", HttpStatus.CONFLICT),
    // §9.4: an admin's move into A5 sends the finished cuts — refused when there is none (a status alone shows nothing).
    TASK_CLIENT_REVIEW_NOTHING_TO_SEND(1562, "Task chưa có video nào xử lý xong để gửi khách — tải bản lên trước", HttpStatus.CONFLICT),
    // R5 / §9.4: a task's client link comes back only through Approve & send (a new link, under the send's lock) — never
    // un-revoked or renamed on the Storage page (a second live link, or the old slug serving an unapproved head).
    REVIEW_CLIENT_LINK_TASK_BOUND(1563, "Link khách của task chỉ được tạo lại bằng Duyệt và gửi khách — không mở lại hay đổi tên ở đây", HttpStatus.CONFLICT),
    // The task is with the client (or completed) but its client link expired or was revoked by hand: copying would hand
    // out a dead door. Re-send it (the chain replaces the link).
    REVIEW_CLIENT_LINK_GONE(1564, "Link khách của task đã hết hạn hoặc bị thu hồi — gửi lại cho khách bằng Duyệt và gửi khách", HttpStatus.CONFLICT),
    // §9.4 / R5: the cut on the reviewer's screen is no longer the head (a newer version finished processing meanwhile) —
    // sending would put a cut nobody reviewed in front of the client.
    REVIEW_SEND_HEAD_CHANGED(1565, "Đã có bản mới hơn bản bạn đang xem — tải lại và duyệt bản mới trước khi gửi khách", HttpStatus.CONFLICT),
    // R5 / R6: the task's own editor approving (or un-approving) their own output is not an internal review — unless the
    // workspace lets them send to the client themselves (Extended editor permissions).
    REVIEW_SELF_APPROVAL_NOT_ALLOWED(1566, "Editor không tự duyệt video của task mình — người có quyền gửi khách sẽ duyệt", HttpStatus.FORBIDDEN),
    // ---- Status automation v2 W5-C (owner 2026-10-04): client contact directory + personal invite links. 1580-1599.
    CLIENT_CONTACT_NOT_FOUND(1580, "Không tìm thấy liên hệ", HttpStatus.NOT_FOUND),
    CLIENT_CONTACT_INVALID_EMAIL(1581, "Email liên hệ không hợp lệ", HttpStatus.BAD_REQUEST),
    CLIENT_CONTACT_INVALID_PHONE(1582, "Số điện thoại phải theo chuẩn quốc tế E.164, ví dụ +84901234567", HttpStatus.BAD_REQUEST),
    // SSRF: the server POSTs to this URL — only a Slack incoming webhook (https://hooks.slack.com/services/...) is accepted.
    CLIENT_CONTACT_INVALID_SLACK_WEBHOOK(1583, "Chỉ nhận Slack incoming webhook dạng https://hooks.slack.com/services/...", HttpStatus.BAD_REQUEST),
    CLIENT_CONTACT_CHANNEL_NEEDS_ADDRESS(1584, "Chỉ bật được kênh khi đã có địa chỉ của kênh đó (email / số điện thoại / Slack webhook)", HttpStatus.BAD_REQUEST),
    CLIENT_CONTACT_PROJECT_INVALID(1585, "Project không thuộc brand này", HttpStatus.BAD_REQUEST),
    CLIENT_CONTACT_ARCHIVED(1586, "Liên hệ đã được lưu trữ", HttpStatus.CONFLICT),
    CLIENT_INVITE_NOT_FOUND(1587, "Không tìm thấy lời mời", HttpStatus.NOT_FOUND),
    // The contact is archived, of another brand, or scoped to another project of the brand than the task's.
    CLIENT_INVITE_CONTACT_NOT_ELIGIBLE(1588, "Liên hệ đã lưu trữ hoặc không thuộc brand / project của task", HttpStatus.BAD_REQUEST),
    CLIENT_INVITE_TASK_HAS_NO_BRAND(1589, "Task chưa gắn brand — gắn task vào một brand trước khi mời khách", HttpStatus.BAD_REQUEST),
    // VX-E01: an INTERNAL brand is team-only — no client link, so no one to invite.
    CLIENT_INVITE_INTERNAL_BRAND(1590, "Brand nội bộ không có khách duyệt", HttpStatus.CONFLICT),
    // Public personal link: unknown token, revoked invite, archived contact, workspace gone — ONE answer, no detail.
    CLIENT_INVITE_UNAVAILABLE(1591, "Link không còn hiệu lực", HttpStatus.NOT_FOUND),
    CLIENT_CONTACT_UNSUBSCRIBE_INVALID(1592, "Link huỷ nhận email không hợp lệ", HttpStatus.NOT_FOUND),
    // QA VQ-02: a voided invoice takes no payment — recording one used to flip it back to PAID.
    FINANCE_INVOICE_VOID_NO_PAYMENT(1593, "Hoá đơn đã huỷ, không ghi nhận thanh toán vào hoá đơn này", HttpStatus.BAD_REQUEST),
    // QA VQ-04: a PAID payroll row is changed only by reverting it first (audited) — confirm used to overwrite it.
    PAYROLL_ALREADY_PAID(1594, "Lương kỳ này đã được ghi trả — hoàn tác thanh toán trước khi ghi lại số khác", HttpStatus.BAD_REQUEST),
    // QA VQ-16 ([ADD-11]): the Manager picked on create / task update must be an active OWNER or ADMIN of the task's workspace.
    TASK_MANAGER_INVALID(1595, "Manager phải là OWNER hoặc ADMIN đang hoạt động của workspace này", HttpStatus.BAD_REQUEST),
    // Payroll period round A (KE-HOACH-KY-LUONG §2.4/§4.5): bonus tiers are rank 1..10, each rank once, percent 0..100 (V83).
    BONUS_TIER_INVALID(1596, "Bậc thưởng không hợp lệ — hạng từ 1 đến 10, mỗi hạng một lần, phần trăm từ 0 đến 100",
            HttpStatus.BAD_REQUEST),
    // QA R3 VQ-03: an Idempotency-Key names ONE Record payment submission; sent again with another payload (client, amount,
    // invoice, method or note) it is refused and nothing is saved — the same key with the same payload returns the payment.
    FINANCE_PAYMENT_KEY_REUSED(1600, "Idempotency-Key này đã được dùng cho một khoản thu khác — tạo key mới cho khoản thu mới",
            HttpStatus.CONFLICT),
    // QA R3 VQ-05: value and wageVND are the same one wage (payroll reads value, profit reads wageVND) — sent together they must agree.
    TASK_WAGE_MISMATCH(1601, "value và wageVND là cùng một tiền công — gửi một trong hai, hoặc hai số bằng nhau",
            HttpStatus.BAD_REQUEST),
    // QA R3 VQ-06: a cancelled or archived task is never billed — refused by the preview, by create and by the atomic claim.
    FINANCE_TASK_NOT_BILLABLE(1602, "Task đã huỷ hoặc đã lưu trữ, không thể lập hoá đơn", HttpStatus.BAD_REQUEST),
    // ---- Payroll period, round A (KE-HOACH-KY-LUONG §4.8, V80-V83). 1608 is round B's (finance); reused: 1197, 1348,
    // 1355, 1357, 1199, 1594, 1103. ----
    // An unknown id and a period of another workspace get the SAME code and body (no probing across workspaces).
    PAYROLL_PERIOD_NOT_FOUND(1603, "Không tìm thấy kỳ lương này trong workspace", HttpStatus.NOT_FOUND),
    // A task joins or leaves only an OPEN period of its own workspace; adjustments go into an OPEN period only.
    PAYROLL_PERIOD_NOT_OPEN(1604, "Kỳ lương này không còn mở — chỉ kỳ đang mở mới nhận hoặc chuyển task", HttpStatus.BAD_REQUEST),
    // Close period with tasks its snapshot does not pay (not Completed, or Completed after the Lock / the legacy payment) and
    // no OPEN period to move them to (PayrollCloseRule).
    PAYROLL_PERIOD_HAS_UNFINISHED_TASKS(1605, "Kỳ lương còn task chưa hoàn tất hoặc chưa được tính lương trong kỳ — chọn một kỳ đang mở để chuyển các task này rồi mới đóng kỳ",
            HttpStatus.BAD_REQUEST),
    // Names are labels, unique per workspace ignoring case ("PayrollPeriod_workspaceId_name_key", V80).
    PAYROLL_PERIOD_NAME_TAKEN(1606, "Workspace đã có kỳ lương trùng tên này", HttpStatus.BAD_REQUEST),
    // Q1=B: the base is computed by the server; recording another figure needs a reason ("Payroll_base_override_reason_check", V81).
    PAYROLL_BASE_OVERRIDE_NEEDS_REASON(1607, "Lương cơ bản khác số hệ thống tính — cần ghi lý do khi sửa", HttpStatus.BAD_REQUEST),
    // Round B (§4.6): an invoice of a period bills only that period's tasks — refused by the preview, by create and by the
    // atomic claim (TaskRepository.claimUnbilledTasksForInvoiceInPeriod), so an id sent straight to create cannot slip in.
    FINANCE_TASK_PERIOD_MISMATCH(1608, "Một số task không thuộc kỳ lương đã chọn cho hoá đơn này", HttpStatus.BAD_REQUEST),
    // Delete period: only an OPEN period without tasks, snapshot rows, adjustments or payroll rows.
    PAYROLL_PERIOD_NOT_EMPTY(1609, "Chỉ xoá được kỳ lương đang mở và chưa có task, điều chỉnh hay dòng lương nào", HttpStatus.BAD_REQUEST),
    // 1610 (PAYROLL_PERIOD_TASK_INVOICED, round D) was removed in round E (owner Q1=B of 2026-10-13: a task's payroll period and
    // its client invoice are independent — an invoiced task changes period freely, the invoice keeps its own). The number stays
    // retired: never reuse it (ErrorCodeRetiredNumbersTest).
    // ---- Video review 2026-10-14, round R0 — member access (SPEC.md §3.1, D1 + D6). 1611-1626 are this plan's. ----
    // Unknown permission or mode, OWN on a money/edit key, PROJECTS with an empty list, or a project outside the profile.
    MEMBER_ACCESS_INVALID(1611, "Thiết lập quyền không hợp lệ — kiểm tra loại quyền, phạm vi và danh sách project", HttpStatus.BAD_REQUEST),
    // The target is not a member, is an OWNER, is the caller, or is not ADMIN where a Supervisor is required.
    MEMBER_ACCESS_TARGET_INVALID(1612, "Không đặt quyền được cho người này", HttpStatus.BAD_REQUEST),
    // A Supervisor without an active delegation, or asking beyond it (key, editor group, ceiling) or beyond their own scope.
    MEMBER_ACCESS_DELEGATION_DENIED(1613, "Bạn không được uỷ quyền cấp quyền này cho người này", HttpStatus.FORBIDDEN),
    // The Owner's delegation itself is malformed: no key, unknown ceiling, PROJECTS without projects, editor not in workspace.
    MEMBER_ACCESS_DELEGATION_INVALID(1614, "Thiết lập uỷ quyền không hợp lệ", HttpStatus.BAD_REQUEST),
    // ---- Video review R2 (SPEC.md §3.2): a view that is OFF for the caller, a project/subfolder outside their grant (same
    // answer: nothing to probe), or a money-only route (finance, the xlsx export) without VIEW_MONEY over the workspace.
    VIEW_NOT_PERMITTED(1615, "Bạn không có quyền xem mục này trong phạm vi đang mở", HttpStatus.FORBIDDEN),
    // Video review R3 (V01 autosave): a Brief save made on a revision that is no longer the stored one — nothing written; the
    // response's data is the current brief (ClientController). Never overwrite newer content with an older draft.
    BRIEF_REVISION_CONFLICT(1616, "Brief vừa được người khác lưu — tải lại hoặc lưu đè có chủ đích", HttpStatus.CONFLICT),
    PROJECT_FOLDER_NOT_ACTIVATED(1617, "Thư mục đang chờ thiết lập nội dung riêng", HttpStatus.CONFLICT),
    PROJECT_FOLDER_ALREADY_ACTIVATED(1618, "Thư mục đã có nội dung độc lập", HttpStatus.CONFLICT),
    FOLDER_COPY_KEY_REUSED(1619, "Mã sao chép đã dùng cho lựa chọn khác", HttpStatus.CONFLICT),
    FOLDER_COPY_NOT_PERMITTED(1620, "Không có quyền sao chép nội dung đã chọn", HttpStatus.FORBIDDEN),
    FOLDER_COPY_NOT_REVERTIBLE(1621, "Lượt sao chép không thể phục hồi lần nữa", HttpStatus.CONFLICT),
    PROJECT_FOLDER_RESOURCE_NOT_FOUND(1622, "Nội dung không tồn tại trong thư mục này", HttpStatus.NOT_FOUND),
    TASK_PROPERTY_UNKNOWN(1623, "Unknown task property", HttpStatus.BAD_REQUEST),
    TASK_RESOURCE_INVALID(1624, "Invalid task resource", HttpStatus.BAD_REQUEST),
    TASK_RESOURCE_FILE_NOT_READY(1625, "Resource file is not ready", HttpStatus.CONFLICT),
    TASK_RESOURCE_LIMIT(1626, "Task resource limit exceeded", HttpStatus.BAD_REQUEST),
    FOLDER_COPY_SOURCE_CHANGED(1627, "Nguồn sao chép đã thay đổi — xem trước lại", HttpStatus.CONFLICT),
    // ---- Invoice editor (2026-10-17, V99). 1628-1634 are this feature's; nothing is written when any of them fires. The
    // checks live in ONE place (finance InvoiceSheet) used by the preview and by create: 1628/1630/1632 make the sheet
    // uncomputable and fail both; 1629/1631/1633 are listed by the preview in `issues` (next to the figures) and raised by
    // create. The ones about ONE field carry it in the error body's `data` ({"<field path>": "<message>"}, the shape of a
    // bean-validation 400) and after ": " in the message. Contract: QA-OUTPUT/invoice-editor/API-CONTRACT.md. ----
    // The sheet has no line at all (no `items`, or `items` empty, and no task selected).
    FINANCE_INVOICE_NO_LINES(1628, "Hoá đơn phải có ít nhất một dòng", HttpStatus.BAD_REQUEST),
    // A custom invoice number already used by another invoice ("Invoice_invoiceNumber_key" is global) — data: invoiceNumber.
    FINANCE_INVOICE_NUMBER_TAKEN(1629, "Số hoá đơn này đã được dùng — chọn số khác", HttpStatus.CONFLICT),
    // One line is unusable: its task is not one of taskIds, its description is blank, its quantity/price/discount is out of
    // range — data: items[i] / items[i].<field>.
    FINANCE_INVOICE_LINE_INVALID(1630, "Một dòng của hoá đơn không hợp lệ", HttpStatus.BAD_REQUEST),
    // The due date falls before the issue date (dates compared, not times) — data: dueDate.
    FINANCE_INVOICE_DUE_BEFORE_ISSUE(1631, "Ngày đến hạn không được trước ngày phát hành", HttpStatus.BAD_REQUEST),
    // The invoice discount given as an amount exceeds the subtotal — data: discountAmount.
    FINANCE_INVOICE_DISCOUNT_TOO_LARGE(1632, "Giảm giá không được lớn hơn tạm tính", HttpStatus.BAD_REQUEST),
    // One text field of the sheet is malformed: invoiceNumber, paymentLink (http/https only), billTo.email, issuer.email,
    // currency, issueDate (more than a year away from today) — data: that field.
    FINANCE_INVOICE_FIELD_INVALID(1633, "Một trường của hoá đơn không hợp lệ", HttpStatus.BAD_REQUEST),
    // The Idempotency-Key of a create was already used for an invoice with another content — create a new key per invoice.
    FINANCE_INVOICE_KEY_REUSED(1634, "Idempotency-Key này đã được dùng cho một hoá đơn khác — tạo key mới cho hoá đơn mới",
            HttpStatus.CONFLICT),
    // E2E_BILLING_FIX C5 (bảng §0.1): "Tiếp tục gói" chỉ hợp lệ khi đang chờ huỷ cuối kỳ (canceledAt) và kỳ chưa hết; thuê bao
    // Paddle đã huỷ HẲN (terminal) hoặc đã hết hạn thì không tiếp tục được — mua lại bằng checkout.
    BILLING_NOTHING_TO_RESUME(1635, "Gói không ở trạng thái chờ huỷ — không có gì để tiếp tục", HttpStatus.BAD_REQUEST),
    // E2E_BILLING_FIX C6: checkout khi gói Paddle đang chờ huỷ cuối kỳ — thay mã 1281 chung chung để FE hiện nút "Tiếp tục gói"
    // (POST /billing/resume) thay vì mua chồng một thuê bao thứ hai.
    BILLING_CANCEL_PENDING_USE_RESUME(1636, "Gói đang chờ huỷ cuối kỳ — bấm \"Tiếp tục gói\" thay vì mua lại",
            HttpStatus.BAD_REQUEST),
    // D1 (Bước 8 bước 4, message #16 "editor nộp productLink (isUserDelivery)"): chuyển Đang thực
    // hiện → Revision mà không kèm productLink là "nộp bài" không có gì để nộp — admin nhận task ở
    // Revision sẽ không có link nào để duyệt. Bắt buộc ở đúng transition này, không phải mọi lần đổi status.
    TASK_PRODUCT_LINK_REQUIRED(1136, "Cần cung cấp productLink khi nộp sản phẩm (Đang thực hiện → Revision)", HttpStatus.BAD_REQUEST),
    // B3 (Bước 8 bước 5): manualGraph rỗng hoặc null — legacy dùng Zod hookGraphSchema, ta không có
    // schema gốc để dịch 1:1 nên chỉ validate cấu trúc tối thiểu (xem comment ở TaskServiceImpl.saveRawFootage).
    TASK_RAW_FOOTAGE_INVALID(1137, "manualGraph không hợp lệ", HttpStatus.BAD_REQUEST),
    // PATCH /tasks/{taskId}: title là partial-update (null = giữ nguyên), nên @NotBlank không dùng
    // được ở DTO — chuỗi toàn khoảng trắng vẫn lọt qua bean validation rồi bị trim() thành "" và xoá
    // trắng title trong DB. B1/B2 chặn bằng @NotBlank, đường sửa task chặn bằng mã này.
    TASK_TITLE_REQUIRED(1138, "Title không được để trống", HttpStatus.BAD_REQUEST),

    // Lỗi F05 · Marketplace (Giai đoạn C/D/E) - tiếp số từ 1138.
    // D1 bước 3 (note 1, check TRONG transaction): workspace ACTIVE nhưng marketplaceOpen=false —
    // business info hợp lệ để lộ (caller đã là member thật của workspace), không phải IDOR.
    TASK_MARKETPLACE_CLOSED(1139, "Phiên chợ hiện đang đóng", HttpStatus.BAD_REQUEST),
    // A2 (message #32): CAS 4 điều kiện (version, assigneeId IS NULL, isArchived=false, status=Đang đợi
    // giao) trả 0 row — umbrella cho MỌI lý do khiến task không còn claim được nữa (đã có người khác
    // nhận, đã bị huỷ, status đã đổi) kể cả version lệch, đúng nhãn alt gốc của diagram gộp chung 1 lỗi.
    TASK_ALREADY_CLAIMED(1140, "Task đã được nhận bởi người khác", HttpStatus.CONFLICT),
    // E1 (nhãn alt returnTask, A5 chốt): chỉ task có claimSource=MARKET mới được trả về phiên chợ —
    // task do admin giao qua C1 (claimSource=ADMIN) phải nhờ admin thu hồi qua C2 (unassign).
    TASK_RETURN_NOT_ALLOWED(1141, "Task này không phải claim từ phiên chợ, không thể trả về", HttpStatus.BAD_REQUEST),
    // E1 (note 2): quá 10 phút kể từ claimedAt thì không được trả task về phiên chợ nữa — editor giữ
    // task, phải nhờ admin thu hồi qua C2 nếu thật sự cần.
    TASK_RETURN_WINDOW_EXPIRED(1142, "Đã quá 10 phút, không thể trả task về phiên chợ", HttpStatus.BAD_REQUEST),
    // E1: task đã rời trạng thái "vừa nhận từ chợ" trước khi editor kịp trả — bị admin huỷ
    // (isArchived=true) hoặc chính editor đã đẩy status đi tiếp (Đang thực hiện/Revision). CONFLICT chứ
    // không BAD_REQUEST như 1141/1142: 2 mã kia là từ chối vĩnh viễn (bản chất task sai), mã này nói
    // "trạng thái đã đổi dưới chân bạn, tải lại đi" — cùng ngữ nghĩa TASK_ALREADY_CLAIMED/1140.
    TASK_RETURN_STATE_INVALID(1143, "Task đã đổi trạng thái, không thể trả về phiên chợ", HttpStatus.CONFLICT),

    // ==== Lỗi F06 · Review upload (R2 + Mux) — tiếp số từ 1143 ====

    // Một mã DUY NHẤT cho mọi kiểu "không được đụng vào tài nguyên review này": không phải thành
    // viên workspace, workspace không ACTIVE, hoặc tài nguyên không tồn tại. Cố ý không phân biệt —
    // phân biệt được nghĩa là API trở thành máy dò id có thật (khuôn IDOR-generic của F02-F05).
    REVIEW_ACCESS_DENIED(1144, "Không có quyền truy cập tài nguyên review này", HttpStatus.FORBIDDEN),
    REVIEW_UPLOAD_SESSION_NOT_FOUND(1145, "Phiên upload không tồn tại", HttpStatus.NOT_FOUND),
    // CONFLICT: "trạng thái đã đổi dưới chân bạn" — vd 2 request cùng complete, hoặc complete một
    // phiên đã abort. Cùng ngữ nghĩa TASK_ALREADY_CLAIMED/1140.
    REVIEW_UPLOAD_STATE_INVALID(1146, "Phiên upload đã đổi trạng thái, vui lòng tải lại", HttpStatus.CONFLICT),
    REVIEW_UPLOAD_EXPIRED(1147, "Phiên upload đã hết hạn, vui lòng bắt đầu lại", HttpStatus.GONE),
    // A5 chốt KHÔNG giới hạn dung lượng theo nghiệp vụ. Mã này chỉ bắn khi chạm trần KỸ THUẬT của
    // R2/S3 (5TB/object, 5GB/part, 10.000 part) — không phải một ngưỡng do ta đặt ra.
    REVIEW_FILE_TOO_LARGE(1148, "File vượt quá giới hạn kỹ thuật của kho lưu trữ", HttpStatus.PAYLOAD_TOO_LARGE),
    // A4 nhận MỌI định dạng video; mã này dành cho file không phải media (magic-bytes không khớp).
    REVIEW_UNSUPPORTED_MEDIA(1149, "Nội dung file không phải video/ảnh hợp lệ", HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    REVIEW_UPSTREAM_ERROR(1150, "Kho lưu trữ hoặc dịch vụ video đang lỗi, vui lòng thử lại", HttpStatus.BAD_GATEWAY),
    REVIEW_WEBHOOK_SIGNATURE_INVALID(1151, "Chữ ký webhook không hợp lệ", HttpStatus.UNAUTHORIZED),
    REVIEW_VERSION_NOT_READY(1152, "Video chưa xử lý xong, chưa thể phát", HttpStatus.CONFLICT),
    // Sequence #10: chỉ người được giao task mới được bàn giao sản phẩm cho task đó.
    REVIEW_TASK_HANDOFF_DENIED(1153, "Chỉ người được giao task mới được nộp sản phẩm cho task này", HttpStatus.FORBIDDEN),
    REVIEW_IDEMPOTENCY_KEY_REQUIRED(1154, "Thiếu header Idempotency-Key", HttpStatus.BAD_REQUEST),

    // ==== Lỗi F07 · Team review + status — tiếp số từ 1154 ====

    // C2 msg#19 (no_task): ReviewAsset tồn tại nhưng taskId null — không có Task nào để duyệt/gửi khách.
    REVIEW_ASSET_HAS_NO_TASK(1155, "Asset này chưa gắn với Task nào", HttpStatus.CONFLICT),
    // C2 msg#20 (archived): Task liên kết đã isArchived=true.
    REVIEW_TASK_ARCHIVED(1156, "Task liên kết đã được lưu trữ, không thể thao tác", HttpStatus.CONFLICT),
    // C2 msg#22: Task.status phải đang ở REVIEW_A2/REVIEW_A4 mới duyệt-gửi-khách được.
    REVIEW_TASK_NOT_READY_TO_SEND(1157, "Task chưa sẵn sàng để duyệt gửi khách", HttpStatus.CONFLICT),
    // C3 msg#38: Task.status phải đang ở REVIEW_A3/REVIEW_A6 mới confirm-fix được.
    REVIEW_TASK_NOT_IN_FEEDBACK(1158, "Task không ở trạng thái đang sửa feedback", HttpStatus.CONFLICT),

    // ==== Lỗi F08 · Guest /r/ decision — tiếp số từ 1158 ====

    // Gộp CHUNG một mã cho "slug không tồn tại" VÀ "đã bị revoke" — msg#5 của diagram: hai case này
    // PHẢI render cùng một màn hình, không phân biệt được, để endpoint không trở thành oracle dò
    // slug thật (khác với A17's đề xuất ban đầu tách 2 mã HTTP status khác nhau — chính điều đó lại
    // TẠO RA oracle qua status code, ngược với mục đích msg#5. Xem F08 checklist §5.6(a)).
    SHARE_UNAVAILABLE(1159, "Link này không khả dụng", HttpStatus.NOT_FOUND),
    // "expired" CÓ màn hình riêng biệt trong diagram (msg#7) — không cần giấu như not_found/revoked.
    SHARE_EXPIRED(1160, "Link đã hết hạn", HttpStatus.GONE),
    SHARE_PASSWORD_REQUIRED(1161, "Link này yêu cầu mật khẩu", HttpStatus.UNAUTHORIZED),
    SHARE_PASSWORD_INCORRECT(1162, "Mật khẩu không đúng", HttpStatus.FORBIDDEN),
    // Dùng chung cho comment (msg#22) và decision (msg#39): chưa có GuestSession và request cũng
    // không kèm name/email để tạo inline — xem F08 checklist §5.6(a).
    GUEST_IDENTITY_REQUIRED(1163, "Vui lòng nhập tên và email", HttpStatus.UNAUTHORIZED),

    // ---- Giai đoạn C (comment + quyết định) ----
    // msg#40-41: versionId có thật nhưng KHÔNG nằm trong board của link này (hoặc không phải bản mới
    // nhất khi showAllVersions=false). 404 chứ không 403 — cùng lý lẽ SHARE_UNAVAILABLE: khách không
    // được phép phân biệt "version của share khác" với "version bịa ra".
    GUEST_VERSION_NOT_IN_SHARE(1164, "Nội dung này không có trong link chia sẻ", HttpStatus.NOT_FOUND),
    // msg#43: quyết định trên bản còn DRAFT hoặc chưa xử lý xong (pipelineStatus != READY).
    GUEST_DECISION_STATE_INVALID(1165, "Bản này chưa sẵn sàng để duyệt", HttpStatus.CONFLICT),
    // msg#47: CAS reviewState thua đua — có người vừa đổi dưới chân, trang sẽ tự tải lại.
    GUEST_DECISION_RACE_LOST(1166, "Trạng thái vừa thay đổi, vui lòng tải lại trang", HttpStatus.CONFLICT),
    // ShareLink.allowComments = false ⇒ khung comment không hiện trên /r/, nên POST tới đó là request
    // giả mạo/lạc hậu. KHÔNG dùng cho ghi chú kèm quyết định (msg#48): ghi chú đó vẫn được lưu, chỉ
    // chuyển thành internal — xem GuestDecisionServiceImpl.persistDecisionNote.
    GUEST_COMMENTS_DISABLED(1167, "Link này không cho phép bình luận", HttpStatus.FORBIDDEN),

    // ---- Giai đoạn D (subscribe / PIN / unsubscribe) ----
    // MỘT mã cho cả bốn trường hợp: chưa từng xin PIN, PIN sai, PIN hết hạn, PIN đã dùng rồi. Tách ra
    // sẽ biến endpoint thành oracle trả lời "email này có đang chờ xác minh trên link này không" cho
    // bất kỳ ai đoán email — cùng lý lẽ đã gộp SHARE_UNAVAILABLE (msg#5). Khách thật luôn có mã trong
    // tay nên không mất gì; kẻ dò thì không học được gì.
    GUEST_PIN_INVALID(1168, "Mã xác minh không đúng hoặc đã hết hạn", HttpStatus.BAD_REQUEST),
    // TÁCH RIÊNG khỏi GUEST_PIN_INVALID một cách có chủ đích, dù nó lộ ra rằng mã từng tồn tại: khách
    // nhập sai 5 lần cần biết vì sao mã vừa chết, nếu không họ sẽ xin mã mới rồi nhập tiếp và không
    // hiểu tại sao vẫn hỏng. Chỉ tới được đây SAU khi đã đoán trúng email + đủ 5 lần thử, tức đã
    // không còn gì để dò nữa.
    GUEST_PIN_TOO_MANY_ATTEMPTS(1169, "Bạn đã nhập sai quá số lần cho phép, vui lòng yêu cầu mã mới", HttpStatus.TOO_MANY_REQUESTS),
    // Token hủy đăng ký không tồn tại. KHÔNG dùng cho "đã hủy rồi" — hủy hai lần là 200 no-op
    // (xem GuestSubscriptionServiceImpl.unsubscribeGuestByToken), vì khách bấm lại link cũ trong hộp
    // thư không phải là một lỗi cần báo.
    GUEST_UNSUBSCRIBE_TOKEN_INVALID(1170, "Link hủy đăng ký không hợp lệ", HttpStatus.NOT_FOUND),

    // ======================= F09 · Client portal (`/share/{token}`) =======================
    // Giai đoạn B — cổng.

    // msg#4-5: MỘT mã duy nhất cho MỌI kiểu hỏng của token: sai định dạng, không tồn tại, đã revoke, hết
    // hạn, client/profile không ACTIVE, và cả A11 (client bị soft-delete). Diagram gọi là "uniform failure"
    // và trả đúng một notFound() — mạnh hơn cả F08, vì F08 còn tách riêng SHARE_EXPIRED (msg#7 của nó có
    // màn hình "hết hạn" riêng). Ở F09 thì KHÔNG: khách cầm token của một client khác, hay đoán bừa
    // token, hay cầm token của client vừa bị xoá — đều phải thấy y hệt nhau, nếu không endpoint thành máy
    // dò trạng thái khách hàng cho bất kỳ ai còn giữ một token cũ. Đừng "cải thiện" thông báo này.
    PORTAL_LINK_UNAVAILABLE(1171, "Link này không khả dụng", HttpStatus.NOT_FOUND),

    // ⚠️ KHÔNG còn nơi nào ném mã này kể từ khi Giai đoạn E (OpenPDF renderer, E1/E2b) đóng — giữ nguyên
    // giá trị số (đã public trong Swagger) thay vì xoá, nhưng đừng đọc comment cũ ("chưa được build") như
    // mô tả hiện tại: nhánh render giờ LUÔN thành công hoặc ném PORTAL_INVOICE_PDF_RENDER_FAILED (1173).
    // Phát hiện lúc dựng bảng rule×path Giai đoạn F (2026-08-27) — mã dự trữ, không phải lỗi.
    PORTAL_INVOICE_PDF_UNAVAILABLE(1172, "Hoá đơn này chưa sẵn sàng để tải, vui lòng liên hệ chúng tôi",
            HttpStatus.SERVICE_UNAVAILABLE),

    // F09 cụm 5 (msg#53) — dựng PDF thất bại. Diagram trả "500 Could not build the PDF", một thông báo
    // chung: nguyên nhân thật (font, dữ liệu snapshot hỏng) là chuyện nội bộ, khách không làm gì được
    // với nó và cũng không nên biết. Chi tiết nằm ở log, kèm invoiceNumber để tra.
    PORTAL_INVOICE_PDF_RENDER_FAILED(1173, "Không dựng được file PDF cho hoá đơn này",
            HttpStatus.INTERNAL_SERVER_ERROR),

    // Giai đoạn C — quyết định của khách + bình luận (msg#14-33).
    //
    // msg#18 (task ngoài phạm vi / scope null) KHÔNG có mã riêng — dùng lại PORTAL_LINK_UNAVAILABLE ở
    // trên. Bản thân câu chữ của msg#18 ("This link is invalid or the deliverable no longer exists")
    // đã gộp hai lý do làm MỘT thông báo; tách ra một mã riêng ở đây sẽ phá đúng nguyên tắc uniform
    // failure mà B5/B7 đã dựng cho cổng — token của khách khác hoặc taskId ngoài phạm vi phải không
    // phân biệt được với "task này không tồn tại".

    // msg#19: đã Hoàn tất HOẶC clientReview đã APPROVED. Guard này chạy TRƯỚC msg#20 (§0.2(2)) — thứ
    // tự đó là hợp đồng, không phải tình cờ.
    PORTAL_TASK_ALREADY_APPROVED(1174, "Công việc này đã được duyệt trước đó", HttpStatus.CONFLICT),

    // msg#20: isClientFacingPhase false — task chưa ở pha khách được phép bấm.
    PORTAL_TASK_NOT_AWAITING_REVIEW(1175, "Công việc này hiện không ở trạng thái chờ bạn duyệt", HttpStatus.CONFLICT),

    // msg#22 (race lost trên CAS) dùng lại TASK_VERSION_CONFLICT (1128) — cùng ý nghĩa "vừa đổi dưới
    // chân, tải lại đi" mà F04/F05 đã định nghĩa, không bịa mã thứ hai cho cùng một tình huống.

    // msg#29: feedback rỗng SAU KHI sanitizeClientText — không phải trước.
    PORTAL_FEEDBACK_REQUIRED(1176, "Vui lòng mô tả cụ thể phần cần chỉnh sửa", HttpStatus.BAD_REQUEST),

    // Bình luận rỗng sau sanitize — cùng họ với PORTAL_FEEDBACK_REQUIRED nhưng khác endpoint (C5,
    // không có trong sequence — thêm theo tinh thần "input rỗng từ khách ẩn danh phải bị chặn" mà
    // msg#29 đã lập tiền lệ cho cụm này).
    PORTAL_COMMENT_BODY_REQUIRED(1177, "Nội dung bình luận không được để trống", HttpStatus.BAD_REQUEST),

    // Giai đoạn D — wizard gửi yêu cầu + chấm sao + đăng ký nhận mail (msg#34-44).

    // §4 rule 5 / D2: Rating.taskId UNIQUE — chấm 2 lần phải là lỗi service, không phải để UNIQUE tự
    // nổ thành 500 (họ F08-15).
    PORTAL_RATING_NOT_ELIGIBLE(1178, "Bạn chỉ có thể chấm sao cho công việc đã duyệt", HttpStatus.CONFLICT),
    PORTAL_RATING_ALREADY_SUBMITTED(1179, "Bạn đã chấm sao cho công việc này rồi", HttpStatus.CONFLICT),

    // msg#39 "Invalid period / Invalid brand" — MỘT thông báo cho cả hai kiểm scope (workspaceId/
    // clientId ngoài phạm vi) cộng link raw không hợp lệ, đúng cách diagram viết (§3 cụm 4 decode).
    PORTAL_REQUEST_SCOPE_INVALID(1180, "Kỳ làm việc hoặc thương hiệu không hợp lệ", HttpStatus.BAD_REQUEST),

    // msg#41: DB create lỗi — nhánh alt riêng của diagram, không phải 500 chung chung không tên.
    PORTAL_REQUEST_SUBMIT_FAILED(1181, "Không gửi được yêu cầu, vui lòng thử lại", HttpStatus.INTERNAL_SERVER_ERROR),

    // D3 — OTP notifyEmail*, cùng khuôn GUEST_PIN_* của F08 D2 nhưng mã riêng: hai bảng khác nhau
    // (ClientShareLink.notifyEmailCodeHash vs GuestEmailVerification), không dùng chung mã lỗi của F08.
    PORTAL_NOTIFY_PIN_INVALID(1182, "Mã xác minh không đúng hoặc đã hết hạn", HttpStatus.BAD_REQUEST),
    PORTAL_NOTIFY_PIN_TOO_MANY_ATTEMPTS(1183, "Bạn đã nhập sai quá số lần cho phép, vui lòng yêu cầu mã mới",
            HttpStatus.TOO_MANY_REQUESTS),
    PORTAL_NOTIFY_UNSUB_TOKEN_INVALID(1184, "Link hủy đăng ký không hợp lệ", HttpStatus.NOT_FOUND),

    // Giai đoạn E3 — tài liệu + zip. Danh sách/link tải không tồn tại đều dùng lại PORTAL_LINK_UNAVAILABLE
    // (allowDownload=false, tài liệu ngoài phạm vi, hoặc rỗng sau khi lọc phạm vi) — cùng nguyên tắc
    // uniform failure của cả module, không mint mã riêng cho một biến thể "không có gì để tải".
    //
    // msg không vẽ nhánh lỗi dựng zip (không có sequence coverage) — 500 chung, lỗi thật nằm ở log kèm
    // assetId để tra, khách không làm gì được với chi tiết I/O của R2.
    PORTAL_DOCUMENT_ZIP_FAILED(1185, "Không dựng được file zip cho các tài liệu này", HttpStatus.INTERNAL_SERVER_ERROR),

    // F10 · Client request inbox. msg#33/#46 — 404 đồng nhất cho id sai, workspaceId sai, hoặc
    // profileId không khớp (đúng nguyên tắc IDOR chung của dự án: không phân biệt "không tồn tại" với
    // "ngoài phạm vi" qua response).
    PORTAL_CLIENT_REQUEST_NOT_FOUND(1186, "Không tìm thấy yêu cầu này", HttpStatus.NOT_FOUND),

    // msg#34/#47 — guard chỉ chặn khi ĐÃ ACCEPTED (không chặn khi đã REJECTED, xem checklist §1/§4:
    // một yêu cầu bị từ chối vẫn có thể được duyệt sau đó, đây là hành vi thật của diagram, không phải lỗi).
    PORTAL_CLIENT_REQUEST_ALREADY_ACCEPTED(1187, "Yêu cầu này đã được duyệt trước đó", HttpStatus.CONFLICT),

    // F11 · Task comments (staff). "Không tìm thấy" đồng nhất cho id sai, comment đã xoá mềm, hoặc comment
    // có thật nhưng thuộc task/workspace khác — cùng nguyên tắc IDOR chung của dự án (không phân biệt qua
    // response, đúng khuôn PORTAL_CLIENT_REQUEST_NOT_FOUND của F10). Bình luận rỗng-sau-sanitize dùng lại
    // PORTAL_COMMENT_BODY_REQUIRED (1177) của F09 — cùng ý nghĩa, không mint mã trùng cho một endpoint khác.
    PORTAL_TASK_COMMENT_NOT_FOUND(1188, "Không tìm thấy bình luận này", HttpStatus.NOT_FOUND),

    // msg#17 — parentId trỏ tới một bình luận không tồn tại, đã xoá mềm, hoặc thuộc task khác.
    PORTAL_TASK_COMMENT_PARENT_INVALID(1189, "Bình luận gốc không tồn tại", HttpStatus.BAD_REQUEST),

    // assignTaskComment: assigneeUserId không phải thành viên của đúng workspace chứa Task này (diagram:
    // "giao cho assigneeUserId thuộc workspace").
    PORTAL_TASK_COMMENT_ASSIGNEE_INVALID(1190, "Người được giao không thuộc workspace này", HttpStatus.BAD_REQUEST),

    // resolveTaskComment gọi trên một bình luận chưa từng giao việc, hoặc đã bị bỏ giao (actionAssignedToId
    // null) — không có "action item mở" nào để đóng.
    PORTAL_TASK_COMMENT_ACTION_NOT_OPEN(1191, "Bình luận này chưa được giao việc", HttpStatus.CONFLICT),

    // reopenTaskComment gọi trên một bình luận chưa từng resolve (actionResolvedAt null).
    PORTAL_TASK_COMMENT_ACTION_NOT_RESOLVED(1192, "Bình luận này chưa được đánh dấu hoàn thành", HttpStatus.CONFLICT),

    // F12 · Notifications. "Không tìm thấy" đồng nhất cho id sai HOẶC thông báo của người khác
    // (NotificationRepository.findByIdAndUserId trả rỗng cho cả hai) — đúng nguyên tắc IDOR chung của dự án,
    // cùng khuôn PORTAL_TASK_COMMENT_NOT_FOUND của F11.
    NOTIFICATION_NOT_FOUND(1193, "Không tìm thấy thông báo này", HttpStatus.NOT_FOUND),

    // msg#69-70 — link huỷ nhận email hỏng vì BẤT KỲ lý do nào (sai chữ ký, hết hạn, sai claim purpose).
    // Một mã duy nhất là có chủ ý: xem javadoc NotificationUnsubscribeTokenUtil.verify.
    //
    // ⚠️ Giai đoạn B CỐ Ý KHÔNG mint hai mã mà checklist Giai đoạn A dự kiến ("digest mode không hợp lệ"
    // msg#43 và "quiet hours ngoài 0-23" msg#44). Cả hai nhánh alt đó được chặn trọn vẹn bởi bean validation
    // trên UpdateNotificationPreferenceRequest (@Pattern / @Min @Max), không có bước xử lý nào sau đó có thể
    // làm giá trị hợp lệ trở thành không hợp lệ — khác PORTAL_COMMENT_BODY_REQUIRED của F09, nơi @NotBlank và
    // mã lỗi kiểm HAI thứ khác nhau (body rỗng lúc gửi, và body rỗng SAU khi sanitize). Mint mã ở đây sẽ tạo
    // ra hằng số không bao giờ được ném. Ghi lại thay vì lặng lẽ bỏ.
    NOTIFICATION_UNSUBSCRIBE_TOKEN_INVALID(1194, "Link huỷ nhận email không hợp lệ hoặc đã hết hạn",
            HttpStatus.BAD_REQUEST),

    // F12 Giai đoạn C — hai mã dưới đây KHÔNG mâu thuẫn với B-2 ở trên, mà là mặt kia của chính lý lẽ đó:
    // mint khi và chỉ khi có một nhánh thật sự ném được. Cả hai đều nằm ngoài tầm với của bean validation.
    //
    // Con trỏ phân trang là tham số query tự do (chuỗi Base64URL do chính response trước trả ra). Trả trang
    // đầu cho một con trỏ rác sẽ khiến client lặp vô hạn qua cùng 20 dòng mà không có tín hiệu nào —
    // xem javadoc NotificationCursor.
    NOTIFICATION_CURSOR_INVALID(1195, "Con trỏ phân trang không hợp lệ", HttpStatus.BAD_REQUEST),

    // updateMyNotificationPreferences nhận clearQuietHours=true CÙNG LÚC với quietHoursStart/End khác null.
    // Đây là ràng buộc CHÉO giữa ba field — @Min/@Max chỉ kiểm từng field một, không diễn đạt được "cái này
    // loại trừ cái kia". Im lặng chọn một vế là cách chắc chắn để người dùng đặt giờ im lặng xong mở lại
    // trang thấy nó biến mất. Xem javadoc UpdateNotificationPreferenceRequest.
    NOTIFICATION_QUIET_HOURS_CONFLICT(1196,
            "Không thể vừa xoá giờ im lặng vừa đặt giờ im lặng trong cùng một yêu cầu",
            HttpStatus.BAD_REQUEST),

    // Lỗi F13 · Payroll — bắt đầu từ 1197. Chỉ mint mã mới cho lỗi mà bean validation không tự chặn
    // được (F12 B-2's rule) — validate số tiền âm/định dạng dùng @DecimalMin trực tiếp trên DTO.
    // msg#15 — calculateMonthlyBonus chặn khi cycle đã khoá. (msg#36/#44 từng chặn cả confirm/revertPayment —
    // đã thay bằng PAYROLL_CYCLE_NOT_LOCKED, xem javadoc PayrollPaymentServiceImpl.)
    PAYROLL_CYCLE_LOCKED(1197, "Kỳ lương này đã bị khóa", HttpStatus.BAD_REQUEST),
    // Workspace.cycleMonth/cycleYear null (chưa từng khớp tên "Tháng M/YYYY" lúc tạo, hoặc tạo trước
    // V4) — nhánh §5 diagram không vẽ, nhưng entry point nào của F13 cũng phải xử lý.
    PAYROLL_CYCLE_UNRESOLVED(1198, "Không xác định được kỳ lương của workspace này", HttpStatus.BAD_REQUEST),
    // msg#19 — calculateMonthlyBonus không có task nào SALARY_COMPLETED trong cycle.
    PAYROLL_NO_COMPLETED_TASKS(1199, "Không có dữ liệu task hoàn tất để tính lương", HttpStatus.BAD_REQUEST),
    // msg#37 — validation DUY NHẤT về tiền trong cả feature (D4): tiền âm hoặc total khác base + bonus.
    PAYROLL_AMOUNT_INVALID(1200, "Số tiền lương không hợp lệ", HttpStatus.BAD_REQUEST),
    // msg#45 — revertPayment không tìm thấy record Payroll để xoá.
    PAYROLL_PAYMENT_NOT_FOUND(1201, "Không tìm thấy record payment để revert", HttpStatus.BAD_REQUEST),
    // msg#22-23 — re-check PayrollLock TRONG advisory-locked transaction thua race (admin khác đã khoá
    // trước). Khác PAYROLL_CYCLE_LOCKED (msg#14 fast-path NGOÀI transaction) ở chỗ đây là kết quả của
    // chính re-check bảo vệ hai lớp (§1 "Answerable from code"), không phải lỗi input.
    PAYROLL_CALCULATION_RACE_LOST(1202, "Kỳ lương đã được tính hoặc khóa bởi thao tác khác",
            HttpStatus.BAD_REQUEST),
    // D9 (Giai đoạn C) — "PAYROLL_CYCLE_UNRESOLVED's sibling" mà §1 D9 gọi tên nhưng chưa mint:
    // Workspace.profileId null chặn cả msg#2 (mở trang, verifyProfileAdminAccess cần profileId để
    // resolve) lẫn msg#20 (đọc BonusConfig, profile-scoped). Fail closed theo Chốt D9 — KHÔNG coi
    // "không có profile" là "không có bonus config, thưởng 0%".
    PAYROLL_PROFILE_UNRESOLVED(1203, "Workspace này chưa được gán vào Profile nào", HttpStatus.BAD_REQUEST),
    // "Khoá kỳ rồi mới trả" (2026-09-14, thay msg#36/#44): bonus chỉ tồn tại khi cycle đã khoá, nên payment ghi SAU
    // khi khoá, bonus phải khớp MonthlyBonus đã tính, và không mở khoá/tính lại khi cycle còn payment.
    PAYROLL_CYCLE_NOT_LOCKED(1355, "Tính thưởng để khoá kỳ lương trước khi ghi nhận thanh toán", HttpStatus.BAD_REQUEST),
    PAYROLL_BONUS_MISMATCH(1356, "Tiền thưởng phải đúng bằng số đã tính cho kỳ này", HttpStatus.BAD_REQUEST),
    PAYROLL_HAS_PAYMENTS(1357, "Kỳ lương đã có thanh toán — hoàn tác các thanh toán trước", HttpStatus.BAD_REQUEST),

    // Lỗi F14 · Finance & invoice — bắt đầu từ 1204. Cùng nguyên tắc F12 B-2/F13: chỉ mint mã mới cho
    // nhánh mà bean validation không tự chặn được. SECURITY_VIOLATION (verifyFinanceAccess/
    // verifyWorkspaceAccess, cả hai resolve về cùng WorkspaceAccessService.verifyAccess — checklist §0/§1)
    // dùng lại WORKSPACE_ACCESS_DENIED (1103), KHÔNG mint FINANCE_ACCESS_DENIED riêng. Workspace.profileId
    // null dùng lại PAYROLL_PROFILE_UNRESOLVED (1203), không mint bản sao cho cùng một điều kiện.

    // msg#20 — createInvoiceRecord: một trong các task được chọn đã INVOICED từ trước (billedCount > 0),
    // pre-check NGOÀI transaction claim (TaskRepository.countByIdInAndInvoiceStatus).
    FINANCE_TASK_ALREADY_INVOICED(1204, "Một số task đã được lập hoá đơn trước đó", HttpStatus.BAD_REQUEST),
    // msg#23-25 — race guard TRONG transaction: claimUnbilledTasksForInvoice trả về ít dòng hơn taskIds
    // gửi lên, nghĩa là một invoice khác đã claim mất một phần tập này giữa lúc pre-check và transaction
    // mở. Cùng ngữ nghĩa PAYROLL_CALCULATION_RACE_LOST (1202): "vừa đổi dưới chân, tải lại đi".
    FINANCE_CONCURRENT_INVOICE(1205, "Một số task vừa được lập hoá đơn bởi thao tác khác, vui lòng tải lại",
            HttpStatus.CONFLICT),
    // msg#46 — recordPayment: amount <= 0.
    FINANCE_INVALID_PAYMENT_AMOUNT(1206, "Số tiền thanh toán không hợp lệ", HttpStatus.BAD_REQUEST),
    // msg#49 — recordPayment: client.findFirst(id, status ACTIVE, profileId) rỗng. Dùng chung 1 mã cho
    // "không tồn tại" và "không thuộc profile/workspace này" — đúng nguyên tắc IDOR-generic của cả dự án.
    FINANCE_CLIENT_NOT_FOUND(1207, "Khách hàng không tồn tại trong workspace này", HttpStatus.NOT_FOUND),
    // §4 state diagram — guard TRƯỚC tx của voidInvoice: "Invoice is already void". Double-void là no-op
    // theo đúng chữ diagram ("voidInvoice lần 2 no-op") — mã này ném ở guard NGOÀI tx (fast-path); re-read
    // TRONG tx dưới pg_advisory_xact_lock cũng có thể ném lại cùng mã nếu thua race (Giai đoạn C).
    FINANCE_INVOICE_ALREADY_VOID(1208, "Hoá đơn này đã bị huỷ trước đó", HttpStatus.BAD_REQUEST),

    // Giai đoạn C (2026-09-01) — D8's chín hành động không có sequence coverage, hai mã còn thiếu.
    // updateBillingProfile/deleteBillingProfile: nạp findByIdAndProfileId rỗng — cùng nguyên tắc IDOR-generic
    // FINANCE_CLIENT_NOT_FOUND đã dùng (một mã cho cả "không tồn tại" lẫn "không thuộc profile này").
    FINANCE_BILLING_PROFILE_NOT_FOUND(1209, "Hồ sơ thanh toán không tồn tại trong workspace này",
            HttpStatus.NOT_FOUND),
    // deletePayment: nạp findByIdAndWorkspaceId rỗng.
    FINANCE_PAYMENT_NOT_FOUND(1210, "Khoản thanh toán không tồn tại trong workspace này", HttpStatus.NOT_FOUND),

    // Giai đoạn E (2026-09-01) — D3 được chốt lại: sản phẩm chọn CHẶN void một invoice đã PAID, khác
    // với đọc mặc định của state diagram (checklist §1 D3 ghi rõ đây là quyết định sản phẩm, không phải
    // suy đoán). Ném TRƯỚC advisory lock, cùng vị trí fast pre-check của FINANCE_INVOICE_ALREADY_VOID.
    // QA R1 review (2026-10-09): cũng ném (dưới khoá) khi hoá đơn còn khoản thu một phần — VQ-02 để hoá đơn đó ở SENT.
    FINANCE_INVOICE_ALREADY_PAID(1211, "Hoá đơn đã có khoản thanh toán, không thể huỷ — xoá các khoản thu trước",
            HttpStatus.BAD_REQUEST),
    // Giai đoạn D rule×path finding #4, chốt lại ở Giai đoạn E: createInvoiceRecord phải từ chối taskIds
    // không thuộc gia đình clientId của request (root + sub-client, cùng phạm vi getUnbilledTasks/msg#7) —
    // trước đây admin (hoặc UI lỗi) có thể gán task của Client X vào hoá đơn của Client Y trong cùng workspace.
    FINANCE_TASK_CLIENT_MISMATCH(1212, "Một số task không thuộc gia đình khách hàng này", HttpStatus.BAD_REQUEST),

    // Lỗi F15 · CRM & share link — bắt đầu từ 1213. Cùng nguyên tắc F12 B-2/F13/F14: chỉ mint mã mới cho
    // nhánh mà bean validation không tự chặn được. UNAUTHORIZED (401) và PROFILE_ACCESS_DENIED (1102, qua
    // ProfileAccessService.verifyAccess) đã có sẵn cho msg#23/#25 — không mint bản sao. msg#24 ("Phiên đăng
    // nhập đã hết hiệu lực", D4 isSessionLive) CỐ Ý CHƯA mint: D4 chưa có lời giải (checklist §1), mint mã
    // trước khi biết chính xác điều kiện nào ném nó là đoán trước một nhánh chưa xác nhận.

    // msg#16 — createClient: parent client đã SOFT_DELETED/MERGED (Giai đoạn C, guard "chặn nếu parent đã
    // vào Thùng rác" trước khi tạo con dưới nó).
    CRM_CLIENT_PARENT_NOT_ACTIVE(1213, "Khách hàng cha không còn hoạt động", HttpStatus.BAD_REQUEST),
    // msg#17 — createClient: trùng tên (NFC-normalize + lowercase, D5) cùng cấp trong cùng profile.
    CRM_CLIENT_DUPLICATE_NAME(1214, "Tên khách hàng đã tồn tại ở cùng cấp trong hồ sơ này", HttpStatus.BAD_REQUEST),
    // msg#27 — createClientShareLink: client.findFirst(id, profileId, status ACTIVE) rỗng. Một mã cho cả
    // "không tồn tại"/"khác profile"/"đã xoá"/"đã gộp" — đúng nguyên tắc IDOR-generic đã dùng khắp dự án
    // (cùng khuôn FINANCE_CLIENT_NOT_FOUND của F14).
    CRM_CLIENT_NOT_FOUND_IN_PROFILE(1215, "Khách hàng không tồn tại trong profile này", HttpStatus.NOT_FOUND),
    // msg#37 — revokeClientShareLink: clientShareLink.findFirst(id, profileId) rỗng (chống cross-profile).
    CRM_SHARE_LINK_NOT_FOUND(1216, "Không tìm thấy link", HttpStatus.NOT_FOUND),
    // msg#38 — revokeClientShareLink: revokedAt đã khác null. Mã riêng khỏi CRM_SHARE_LINK_NOT_FOUND vì
    // diagram vẽ hai chuỗi lỗi khác nhau cho hai nhánh alt khác nhau (msg#37 vs #38).
    CRM_SHARE_LINK_ALREADY_REVOKED(1217, "Link đã bị thu hồi trước đó", HttpStatus.BAD_REQUEST),

    // F15 Giai đoạn G (2026-09-02) — D3 backlog: deleteClient/restoreClient/permanentlyDeleteClient/
    // getTrashedClients/getClientDetail (checklist Giai đoạn F, D8-D11). restoreClient dùng lại
    // CRM_CLIENT_PARENT_NOT_ACTIVE (1213) và CRM_CLIENT_DUPLICATE_NAME (1214); mọi method mới dùng lại
    // CRM_CLIENT_NOT_FOUND_IN_PROFILE (1215) cho "không tồn tại/khác profile" — không mint bản sao.
    CRM_CLIENT_NOT_SOFT_DELETED(1218, "Khách hàng này không nằm trong thùng rác", HttpStatus.BAD_REQUEST),
    CRM_CLIENT_RESTORE_WINDOW_EXPIRED(1219, "Đã quá hạn khôi phục khách hàng", HttpStatus.BAD_REQUEST),
    // D6 (Giai đoạn C, chốt 2026-09-01) — còn khách hàng con status khác MERGED.
    CRM_CLIENT_HAS_ACTIVE_CHILDREN(1220, "Không thể xoá vĩnh viễn: còn khách hàng con đang hoạt động", HttpStatus.BAD_REQUEST),
    // D10 — dịch từ DataIntegrityViolationException thật (Invoice_clientId_fkey RESTRICT), không phải pre-check.
    CRM_CLIENT_HAS_INVOICE(1221, "Không thể xoá vĩnh viễn: khách hàng còn hoá đơn", HttpStatus.BAD_REQUEST),

    // H7 (F09-19) / BG1, 2026-09-03 — cổng mật khẩu của ClientShareLink. Cột `passphraseHash` tồn tại
    // từ V1__baseline.sql nhưng KHÔNG service nào đọc; hai mã này là phần thực thi còn thiếu.
    //
    // ⚠️ HAI MÃ RIÊNG, KHÔNG GỘP VÀO PORTAL_LINK_UNAVAILABLE (1171) — và đây là một ngoại lệ có chủ ý
    // với luật "uniform failure" của msg#4-5, không phải quên. Luật đó tồn tại để người NGOÀI không dò
    // được token nào có thật; nhưng để tới được hai mã này, người gọi ĐÃ cầm một token hợp lệ, chưa
    // revoke, chưa hết hạn, của một client còn sống. Không còn gì để giấu, và một link yêu cầu mật
    // khẩu mà trả 404 giống hệt link bịa thì chính người có mật khẩu cũng không biết phải làm gì.
    // Đây đúng là cách F08 phân biệt SHARE_PASSWORD_REQUIRED (1161) khỏi SHARE_UNAVAILABLE.
    PORTAL_PASSPHRASE_REQUIRED(1222, "Link này yêu cầu mật khẩu", HttpStatus.UNAUTHORIZED),
    PORTAL_PASSPHRASE_INCORRECT(1223, "Mật khẩu không đúng", HttpStatus.FORBIDDEN),

    // Lỗi P6 Giai đoạn C · lane Profile (thùng rác Profile) — bắt đầu từ 1224. Nguyên tắc D4 của
    // P6_TRASH_RESTORE_CHECKLIST: KHÔNG mint mã mới cho thứ đã có mã. Cụ thể, bốn thứ sau dùng LẠI mã cũ:
    // "không có ProfileAccess" / "role thấp hơn OWNER" ⇒ PROFILE_ACCESS_DENIED (1102, qua
    // ProfileAccessService.verifyAccess); "profileId không tồn tại" ⇒ cũng 1102 (chặn dò UUID, không
    // phân biệt với "không có quyền" — B4/C2 của F02). Bốn mã dưới đây là bốn điều kiện THẬT SỰ mới.
    //
    // Đối xứng có chủ đích với cặp CRM_CLIENT_NOT_SOFT_DELETED (1218) /
    // CRM_CLIENT_RESTORE_WINDOW_EXPIRED (1219) — cùng hai cổng, cùng cửa sổ 30 ngày, chỉ khác entity.
    PROFILE_NOT_SOFT_DELETED(1224, "Profile này không nằm trong thùng rác", HttpStatus.BAD_REQUEST),
    PROFILE_RESTORE_WINDOW_EXPIRED(1225, "Đã quá hạn khôi phục Profile", HttpStatus.BAD_REQUEST),

    // C3 — guard "profile cuối cùng". SUY RA từ F02 landing-workspace, KHÔNG có trên diagram P6: xoá
    // profile cuối cùng của một user để lại một tài khoản đăng nhập được nhưng không vào được đâu, và
    // claim activeProfileId trong JWT đang cầm trỏ vào một profile trong thùng rác.
    PROFILE_LAST_ACTIVE(1226, "Không thể xoá Profile cuối cùng của bạn", HttpStatus.BAD_REQUEST),

    // C8 — một profile trong thùng rác KHÔNG dùng được: không tạo workspace, không select, không landing,
    // không xin cross-team. Mã RIÊNG chứ không gộp vào PROFILE_ACCESS_DENIED (1102) vì để tới được câu
    // này người gọi ĐÃ có ProfileAccess hợp lệ — không còn gì để giấu, và một OWNER bị 403 "không có
    // quyền" trên chính profile mình vừa xoá thì không cách nào đoán ra là phải bấm Khôi phục. Cùng lý lẽ
    // ngoại lệ mà PORTAL_PASSPHRASE_REQUIRED (1222) ngay trên đã viết ra.
    PROFILE_SOFT_DELETED(1227, "Profile này đang nằm trong thùng rác", HttpStatus.BAD_REQUEST),

    // Lỗi P6 Giai đoạn E · lane Review (thùng rác review) — bắt đầu từ 1228. Nguyên tắc D4 giữ nguyên:
    // "item không tồn tại" và "item thuộc workspace khác" đều dùng LẠI REVIEW_ACCESS_DENIED (1144) —
    // hai trường hợp đó BẮT BUỘC không phân biệt được (javadoc ReviewAccessGuard, tầng "vào theo id của
    // tài nguyên review"); "workspace trong thùng rác" dùng lại WORKSPACE_NOT_ACTIVE; "không phải thành
    // viên" dùng lại WORKSPACE_ACCESS_DENIED. Chỉ đúng MỘT điều kiện là mới.
    //
    // ⚠️ KHÔNG tái dùng NOTIFICATION_CURSOR_INVALID (1195) dù nghĩa gần như trùng: tên mã là một phần
    // hợp đồng mà client đọc, và một endpoint review trả về mã mang chữ NOTIFICATION là thứ người tích
    // hợp phải đoán. Cùng lý lẽ F12 đã mint 1195 thay vì gộp vào VALIDATION_ERROR.
    REVIEW_TRASH_CURSOR_INVALID(1228, "Con trỏ phân trang không hợp lệ", HttpStatus.BAD_REQUEST),

    // 1229 — vá một lỗ mà chính Giai đoạn E vừa mở ra, tìm thấy khi build Giai đoạn F (`P6-19`).
    // Thư mục gốc của workspace là HẠ TẦNG, không phải nội dung người dùng: `ReviewFolderPathResolver
    // .ensureRootFolder` tra nó bằng `findBySystemKey`, câu này KHÔNG lọc `deletedAt`. Bỏ root vào thùng
    // rác ⇒ mọi upload sau đó rơi vào một folder đã xoá, và KHÔNG dựng lại được cái mới vì
    // `ReviewFolder_systemKey_key` là UNIQUE TOÀN CỤC. Không có endpoint nào tự gỡ được.
    REVIEW_TRASH_SYSTEM_FOLDER(1229, "Không thể xoá thư mục hệ thống của workspace", HttpStatus.BAD_REQUEST),

    // 1230 — Giai đoạn F. Hai partial unique index (`review_folder_name_per_parent` V1:3630,
    // `review_asset_name_per_folder` V1:3623) đều loại hàng đã xoá mềm ra, nên trong lúc một mục nằm
    // trong thùng rác thì tên của nó được tái dùng — và lượt khôi phục đẩy nó TRỞ LẠI tập còn sống.
    // Cùng hình dạng `F02-1` của `restoreWorkspace`, và xử lý theo đúng tiền lệ đó: cả lượt hỏng, báo rõ.
    // Phương án "khôi phục một phần + trả `skipped[]`" (khuôn `P6-11`/B2c của lane Client) là một quyết
    // định sản phẩm, chưa hỏi — xem `P6-21`.
    REVIEW_TRASH_RESTORE_NAME_CONFLICT(1230, "Không thể khôi phục: đã có mục trùng tên ở vị trí cũ",
            HttpStatus.BAD_REQUEST),

    // Lỗi P8 Giai đoạn C · changePassword — bắt đầu từ 1231. ⚠️ Checklist P8 mục C3 ghi "bắt đầu 1224",
    // rồi lượt Giai đoạn B sửa thành "1230" — CẢ HAI đều đã hết hạn lúc đọc tới: P6 Giai đoạn C/E lấy
    // 1224-1229 và Giai đoạn F lấy 1230 ngay dòng trên. Đây là lần thứ hai một con số "mã trống tiếp
    // theo" viết trong tài liệu bị tiêu mất trước khi ai đó dùng nó ⇒ luật: ĐỌC file này, đừng đọc
    // checklist.
    //
    // Cả hai mã dưới đều mang thông điệp NGUYÊN VĂN của hệ cũ (D9 — "đây là chữ người dùng đọc").
    // Không diễn đạt lại, kể cả khi câu nghe dài.

    // Cố ý TÁCH khỏi INVALID_CREDENTIALS (1003, "Email/tên đăng nhập hoặc mật khẩu không chính xác"):
    // 1003 là câu của màn hình đăng nhập và mơ hồ CÓ CHỦ ĐÍCH (chống oracle dò email tồn tại). Ở đây
    // người gọi đã đăng nhập rồi — danh tính không còn là bí mật cần bảo vệ — nên câu mơ hồ chỉ làm
    // người dùng đoán xem mình gõ sai ô nào. Hệ cũ cũng tách (`profile-actions.ts:573`).
    PASSWORD_CURRENT_INCORRECT(1231, "Mật khẩu hiện tại không đúng", HttpStatus.BAD_REQUEST),

    // Tài khoản Google chưa từng có mật khẩu ⇒ không có "mật khẩu hiện tại" để so. Thông điệp phải
    // CHỈ ĐƯỜNG, không chỉ từ chối: người dùng không tự biết rằng luồng "Quên mật khẩu" là cách đặt
    // mật khẩu LẦN ĐẦU cho tài khoản OAuth. Nguyên văn `profile-actions.ts:567`.
    PASSWORD_NOT_SET_GOOGLE_ACCOUNT(1232,
            "Tài khoản này đăng nhập bằng Google. Dùng \"Quên mật khẩu\" để đặt mật khẩu lần đầu.",
            HttpStatus.BAD_REQUEST),

    // Loi P8 Giai doan D - updateProfileSettings - 1233. Nguyen van he cu
    // (`profile-actions.ts:386`). Mot PATCH khong mang truong nao la LOI chu khong phai no-op im
    // lang: client gui than rong gan nhu luon la bug phia client (quen serialize form), va tra 200
    // se lam no trong nhu da luu thanh cong.
    PROFILE_SETTINGS_NO_CHANGES(1233, "Không có thay đổi nào.", HttpStatus.BAD_REQUEST),

    // 1234/1235 — hai thông điệp nguyên văn hệ cũ (`profile-actions.ts:363-364`). KHÔNG dùng
    // bean validation (@NotBlank/@Size) cho hai luật này: `UpdateProfileSettingsRequest` phải phân
    // biệt "vắng mặt" với "null tường minh" nên nó không thể mang @NotBlank — một trường vắng mặt
    // sẽ bị @NotBlank chặn oan. Luật vì thế nằm trong service, sau khi biết trường có được gửi hay
    // không, và cần mã lỗi riêng để giữ đúng chữ người dùng đọc.
    PROFILE_NAME_REQUIRED(1234, "Tên Profile không được để trống.", HttpStatus.BAD_REQUEST),
    PROFILE_NAME_TOO_LONG(1235, "Tên Profile không được quá 50 ký tự.", HttpStatus.BAD_REQUEST),

    // Loi P8 Giai doan E - tag library - 1236..1240. Kiem ErrorCode.java truoc khi mint tiep.
    //
    // ⚠️ Thong diep cua 5 ma nay la TIENG ANH, va do la nguyen van he cu
    // (`tag-actions.ts:70,71,84,109,163`). He cu khong nhat quan ngon ngu: cac luong Profile/mat khau
    // viet tieng Viet, rieng tag-actions viet tieng Anh. §1.1 noi giu chu nguoi dung doc, khong dien
    // dat lai - nen giu nguyen ca su khong nhat quan do. Doi sang tieng Viet la mot quyet dinh SAN
    // PHAM (dong bo ngon ngu toan he), phai lam mot luot cho tat ca, khong lam len trong mot giai doan.
    //
    // ⚠️ Diagram msg#32 gop hai dieu kien thanh MOT nhanh alt: "Da dat gioi han 15 tags hoac Tag da
    // ton tai". He cu tra ve HAI thong diep RIENG (`tag-actions.ts:75` va `:83`). Giu hai ma rieng:
    // gop lai se bat nguoi dung doan xem ho vuong cai nao. Xem `P8-16`.
    TAG_LIMIT_REACHED(1236, "Đã đạt giới hạn 15 tags", HttpStatus.BAD_REQUEST),
    TAG_ALREADY_EXISTS(1237, "Tag đã tồn tại", HttpStatus.BAD_REQUEST),
    TAG_NAME_EMPTY(1238, "Tag name cannot be empty", HttpStatus.BAD_REQUEST),
    TAG_NAME_TOO_LONG(1239, "Tag name too long (max 30 chars)", HttpStatus.BAD_REQUEST),
    TAG_NOT_FOUND(1240, "Tag not found", HttpStatus.NOT_FOUND),
    TAG_NOT_OWNED(1241, "Invalid tag IDs: some tags do not belong to you", HttpStatus.FORBIDDEN),

    // Loi P8 Giai doan F - upload anh - 1242/1243. Thong diep nguyen van msg#6 va msg#8 cua
    // sequence diagram, cung la thong diep he cu tra ve.
    //
    // ⚠️ MOT ma cho CA HAI dieu kien "sai dinh dang" va "qua dung luong" - do la diagram noi
    // (msg#6 gop chung mot nhanh alt) VA he cu noi (`upload-actions.ts` tra cung mot cau cho ca
    // hai). Khac han cap TAG_LIMIT_REACHED/TAG_ALREADY_EXISTS o Giai doan E, noi diagram gop nhung
    // he cu TACH - o do lay theo he cu, o day he cu cung gop. Nguon su that la HE CU, khong phai
    // mot quy tac chung ve "nen gop hay nen tach".
    IMAGE_INVALID_OR_TOO_LARGE(1242, "Định dạng không hỗ trợ hoặc quá 10MB", HttpStatus.BAD_REQUEST),
    IMAGE_PROCESSING_FAILED(1243, "Không xử lý được ảnh", HttpStatus.BAD_REQUEST),

    // Loi P4 Giai doan B - hien dien nguoi dung - 1244.
    //
    // He cu KHONG co ma loi nao cho viec nay: union type cua `pingHeartbeat` khai bon gia tri
    // ('ONLINE'|'AWAY'|'BUSY'|'OFFLINE') va TypeScript chan gia tri la ngay luc bien dich, nen server
    // khong bao gio phai tu choi mot chuoi la. Bo mot HTTP API vao cho do lam bien mat lop chan day:
    // client bay gio gui duoc bat ky chuoi nao.
    //
    // Chon TU CHOI thay vi ghi im lang, va do la mot khac biet co y so voi he cu (`D3`/`P4-5`):
    // BUSY/OFFLINE la hai dead state - khong UI nao gui chung, chinh state diagram tu thu the. Ghi
    // nhan mot trang thai khong man hinh nao hien thi la tao du lieu khong ai doc duoc va khong ai
    // giai thich duoc ve sau.
    PRESENCE_STATUS_INVALID(1244, "Trạng thái hiện diện không hợp lệ (chỉ nhận ONLINE hoặc AWAY)",
            HttpStatus.BAD_REQUEST),

    // P4 Giai doan C6 (chot 2026-09-05) - lam moi bang vang dang trong 30 giay cooldown.
    //
    // Ma RIENG, khong dung chung TOO_MANY_REQUESTS: he cu dat cooldown 30s o PHIA CLIENT
    // (RefreshLeaderboardButton), hien toast binh thuong khi con dang cho, khac han voi "bi chan vi
    // lam dung". Ban port dat tran nay o SERVER (client cu khong bo qua duoc, cURL cung khong), nhung
    // giu nguyen HANH VI NGUOI DUNG THAY (toast "dang cho 30s") bang cach cho client phan biet duoc
    // hai tinh huong qua ma loi khac nhau, thay vi ca hai deu ra 429 TOO_MANY_REQUESTS giong nhau.
    LEADERBOARD_REFRESH_COOLDOWN(1245, "Bảng xếp hạng vừa được làm mới, vui lòng chờ 30 giây",
            HttpStatus.TOO_MANY_REQUESTS),

    // 1246 (error log entry not found) retired in round E (owner decision 2026-10-13): never reuse the number
    // (ErrorCodeRetiredNumbersTest).

    // P4 Giai doan G3 (2026-09-06) - `trackingSessionId` gui len DA THUOC VE mot nguoi khac.
    //
    // Day la lo hong duy nhat ma viec tach bang KHONG tu dong dong lai (`P4-27`): khoa chinh cua
    // "AnalyticsSession" do CLIENT cap (cookie `tracking_session_id` cua he cu), va he cu `upsert`
    // theo khoa do MA KHONG kiem ai dang so huu hang. Bat mot id cua nguoi khac thi ghi de duoc
    // endTime/ipAddress cua ho - va tu Giai doan F tro di, con GAN duoc su kien vao phien cua ho.
    //
    // 403 chu khong phai 404: khac han hinh dang IDOR-generic cua F02 (`WORKSPACE_ACCESS_DENIED`),
    // vi o day su ton tai cua id KHONG phai bi mat - chinh nguoi goi vua gui id do len, va mot ke
    // muon do id se phai doan trung mot UUIDv4. Tra 404 se buoc client hop le phai doan xem
    // "phien cua minh bi mat hay minh dang dam vao phien nguoi khac".
    ANALYTICS_SESSION_OWNER_MISMATCH(1247, "Phiên phân tích này thuộc về người dùng khác",
            HttpStatus.FORBIDDEN),

    // P4 Giai doan F1 (2026-09-06) - lo su kien tro vao mot phien phan tich KHONG ton tai.
    //
    // `Event.sessionId` la FK NOT NULL, nen neu khong kiem o day thi Postgres se nem loi rang buoc
    // khoa ngoai va client nhan mot 500 khong doc duoc. 404 chu khong phai 400: id nay tro vao mot
    // tai nguyen, va tai nguyen do khong co.
    //
    // Endpoint nay CO Y khong tu tao phien khi thieu: duong ghi vao "AnalyticsSession" phai la MOT
    // (nhip tim, G3), vi moi duong ghi la mot cho phai kiem quyen so huu - va cho thu hai se bi quen.
    // Client gap ma nay thi gui mot nhip tim truoc roi gui lai lo.
    ANALYTICS_SESSION_NOT_FOUND(1248, "Phiên phân tích không tồn tại hoặc đã kết thúc",
            HttpStatus.NOT_FOUND),

    // P4 Giai doan F3 (2026-09-06) - `metadata` cua mot su kien vuot tran 4 KB sau khi tuan tu hoa.
    //
    // Cot la jsonb khong gioi han VA du lieu do client khai tu do: khong co tran thi mot request hop
    // le ghi duoc vai megabyte moi su kien, 50 su kien mot lo. He cu khong co tran nao vi duong ghi
    // cua no da bi xoa truoc khi ai kip nghi toi (`P4-28`).
    //
    // Ma RIENG thay vi BAD_REQUEST chung: client can phan biet "payload cua toi qua to" (cat bot
    // metadata roi gui lai duoc) voi "than request sai dinh dang" (khong gui lai duoc).
    EVENT_METADATA_TOO_LARGE(1249, "Dữ liệu kèm theo của sự kiện vượt quá giới hạn cho phép",
            HttpStatus.BAD_REQUEST),

    // Loi P5 - Impersonation - 1250/1251/1252. Chot 2026-09-07 qua AskUserQuestion: chi
    // UserRole.ADMIN duoc dong vai.
    //
    // Ma RIENG thay vi FORBIDDEN(403) chung, va o day viec "noi ro ly do" la AN TOAN chu khong phai
    // ro ri: nguoi goi da biet role cua chinh minh, cau tra loi khong them thong tin nao ve HE
    // THONG. Nguoc lai voi khuon 1103 (WORKSPACE_ACCESS_DENIED) - o do ma generic la co y, vi phan
    // biet "khong ton tai" voi "cua tenant khac" moi la thu ro ri.
    IMPERSONATE_NOT_ALLOWED(1250, "Chỉ quản trị viên hệ thống mới được đóng vai người dùng khác",
            HttpStatus.FORBIDDEN),

    // Target ton tai nhung KHONG o trang thai dong vai duoc (role LOCKED, hoac dang trong cua so
    // lockedUntil). Tach khoi USER_NOT_FOUND co chu dich: admin can phan biet "go id sai" voi "dung
    // nguoi nhung tai khoan dang bi khoa".
    // AF E1 (2026-09-14, D-AF-18): dich la UserRole.ADMIN co ma rieng IMPERSONATE_TARGET_ADMIN (1358, 403) — khong gop vao day.
    IMPERSONATE_TARGET_INVALID(1251, "Tài khoản này đang bị khóa, không thể đóng vai",
            HttpStatus.BAD_REQUEST),

    // OPEN_ITEMS H22 (P8-7) - sequence P8 msg#17 ve nhanh "Khong the doi mat khau khi dang
    // impersonation". Mon no nay duoc ghi tu 2026-09-04 voi dieu kien kich hoat la "NGAY P5 viet
    // dong code dau tien", va do la 2026-09-06. Vi sao nhanh nay ton tai: changePassword bump
    // sessionVersion + thu hoi moi refresh token, nen mot admin dang dong vai se da nan nhan ra
    // khoi MOI thiet bi bang mot hanh dong ho khong thuc hien.
    IMPERSONATE_ACTION_BLOCKED(1252, "Không thể thực hiện thao tác này trong phiên đóng vai",
            HttpStatus.FORBIDDEN),

    // No admin-on-admin impersonation: it hands one admin another's full powers, and from inside that
    // session they could impersonate a third account with the original admin's id gone from the token.
    IMPERSONATE_TARGET_ADMIN(1358, "Không thể đóng vai một quản trị viên hệ thống khác",
            HttpStatus.FORBIDDEN),

    // setClientGroup: only root clients sit under a sidebar group — a sub-client shows under its parent.
    CRM_CLIENT_GROUP_ROOT_ONLY(1359, "Chỉ brand gốc mới được xếp vào folder", HttpStatus.BAD_REQUEST),

    // VX-NAV-FOLDER-CREATE (V57) — brand folders.
    BRAND_FOLDER_NOT_FOUND(1412, "Không tìm thấy folder brand", HttpStatus.NOT_FOUND),
    BRAND_FOLDER_NAME_TAKEN(1413, "Đã có folder trùng tên", HttpStatus.CONFLICT),
    BRAND_FOLDER_NAME_REQUIRED(1415, "Tên folder không được để trống", HttpStatus.BAD_REQUEST),

    BRAND_FOLDER_LIMIT(1414, "Mỗi agency tối đa 50 folder brand", HttpStatus.BAD_REQUEST),
    // Velox project links (V30). NOT_FOUND also covers another profile's link id (probe-safe).
    CRM_CLIENT_TIMELINE_INVALID(1411,
            "Ngày kết thúc phải sau ngày bắt đầu, và phải đặt cả hai hoặc bỏ trống cả hai", HttpStatus.BAD_REQUEST),

    CRM_CLIENT_LINK_NOT_FOUND(1360, "Không tìm thấy link", HttpStatus.NOT_FOUND),
    CRM_CLIENT_LINK_INVALID_URL(1361, "Link phải là địa chỉ http(s) hợp lệ", HttpStatus.BAD_REQUEST),
    CRM_CLIENT_LINK_LIMIT(1362, "Project đã đủ 50 link", HttpStatus.BAD_REQUEST),
    // V59 — "+ New page" on a project. NOT_FOUND also covers another profile's page id (probe-safe).
    CRM_CLIENT_PAGE_NOT_FOUND(1500, "Không tìm thấy trang", HttpStatus.NOT_FOUND),
    CRM_CLIENT_PAGE_LIMIT(1501, "Project đã đủ 20 trang", HttpStatus.BAD_REQUEST),
    CRM_CLIENT_PAGE_INVALID(1502, "Trang cần loại (DOCUMENT hoặc LINKS) và nội dung hợp lệ", HttpStatus.BAD_REQUEST),
    // V60 — the Project Level View's stage.
    CRM_CLIENT_STAGE_INVALID(1503,
            "Giai đoạn phải là IN_PROGRESS, IN_REVISIONS, CLIENT_APPROVAL, DONE hoặc ARCHIVED", HttpStatus.BAD_REQUEST),
    // V61 — a task's "Project file" tab. NOT_FOUND also covers another task's or agency's file id (probe-safe).
    TASK_PROJECT_FILE_NOT_FOUND(1504, "Không tìm thấy file project", HttpStatus.NOT_FOUND),
    TASK_PROJECT_FILE_TOO_LARGE(1505, "File project vượt quá 2 GB", HttpStatus.BAD_REQUEST),
    TASK_PROJECT_FILE_NOT_UPLOADED(1506, "File project chưa được tải lên xong", HttpStatus.BAD_REQUEST),
    TASK_PROJECT_FILE_LIMIT(1507, "Task đã có 20 bản sao lưu — xoá bớt bản cũ trước", HttpStatus.BAD_REQUEST),
    TASK_PROJECT_FILE_EDIT_DENIED(1508, "Chỉ admin hoặc người được giao task mới sửa được phần bàn giao",
            HttpStatus.FORBIDDEN),
    TASK_HANDOFF_LINK_INVALID(1509, "Link phải là địa chỉ http(s) hợp lệ", HttpStatus.BAD_REQUEST),
    TASK_HANDOFF_PACKAGE_FAILED(1510, "Không tạo được gói bàn giao", HttpStatus.INTERNAL_SERVER_ERROR),
    // Velox project folders (V32). NOT_FOUND also covers another workspace's folder id (probe-safe).
    PROJECT_FOLDER_NOT_FOUND(1363, "Không tìm thấy thư mục", HttpStatus.NOT_FOUND),
    PROJECT_FOLDER_NAME_TAKEN(1364, "Project đã có thư mục trùng tên", HttpStatus.CONFLICT),
    PROJECT_FOLDER_LIMIT(1365, "Project đã đủ 100 thư mục", HttpStatus.BAD_REQUEST),
    // A task only files into a folder of its own project.
    PROJECT_FOLDER_CLIENT_MISMATCH(1366, "Task không thuộc project của thư mục này", HttpStatus.BAD_REQUEST),
    // Review comment drawing (annotation jsonb) over 64 KB serialized.
    REVIEW_COMMENT_ANNOTATION_TOO_LARGE(1367, "Hình vẽ quá lớn — hãy vẽ ít nét hơn", HttpStatus.BAD_REQUEST),
    // Velox HQ (V34). NOT_FOUND also covers another agency's board/folder id (probe-safe).
    HQ_BOARD_NOT_FOUND(1368, "Không tìm thấy board", HttpStatus.NOT_FOUND),
    HQ_FOLDER_NOT_FOUND(1369, "Không tìm thấy thư mục", HttpStatus.NOT_FOUND),
    HQ_FOLDER_NAME_TAKEN(1370, "HQ đã có thư mục trùng tên", HttpStatus.CONFLICT),
    HQ_LIMIT(1371, "HQ đã đủ số board / thư mục tối đa", HttpStatus.BAD_REQUEST),
    HQ_NOT_EDITOR(1372, "Chỉ người tạo hoặc quản trị agency mới sửa được", HttpStatus.FORBIDDEN),
    HQ_NAME_REQUIRED(1373, "Tên board không được để trống", HttpStatus.BAD_REQUEST),
    HQ_STAGE_NOT_FOUND(1374, "Không tìm thấy cột", HttpStatus.NOT_FOUND),
    HQ_ITEM_NOT_FOUND(1375, "Không tìm thấy item", HttpStatus.NOT_FOUND),
    HQ_LAST_STAGE(1376, "Board phải còn ít nhất một cột", HttpStatus.BAD_REQUEST),
    HQ_ASSIGNEE_NOT_ON_TEAM(1377, "Người này không thuộc team của agency", HttpStatus.BAD_REQUEST),
    // HQ item page (V36). The document autosaves with compare-and-set: a stale base version is refused, never merged.
    HQ_DOCUMENT_CONFLICT(1378, "Tài liệu vừa được người khác lưu — tải lại để xem bản mới", HttpStatus.CONFLICT),
    HQ_NOTHING_TO_ANNOUNCE(1379, "Không có thay đổi nào chưa thông báo", HttpStatus.BAD_REQUEST),
    HQ_COMMENT_NOT_FOUND(1380, "Không tìm thấy bình luận", HttpStatus.NOT_FOUND),
    HQ_FILE_NOT_FOUND(1381, "Không tìm thấy file", HttpStatus.NOT_FOUND),
    HQ_FILE_TOO_LARGE(1382, "File vượt quá 200 MB", HttpStatus.BAD_REQUEST),
    HQ_FILE_NOT_UPLOADED(1383, "File chưa được tải lên xong", HttpStatus.BAD_REQUEST),
    // VX-D26 — a DOCUMENT task's text autosaves with compare-and-set, like the HQ document.
    TASK_DOCUMENT_CONFLICT(1384, "Tài liệu vừa được người khác lưu — tải lại để xem bản mới", HttpStatus.CONFLICT),
    TASK_NOT_DOCUMENT(1385, "Task này không phải loại tài liệu", HttpStatus.BAD_REQUEST),
    // VX-D28 — a Viewer portal link can read comments but not post or react.
    // VX-D29 — project discussion (team only).
    DISCUSSION_PROJECT_NOT_FOUND(1388, "Không tìm thấy dự án", HttpStatus.NOT_FOUND),
    DISCUSSION_MESSAGE_NOT_FOUND(1389, "Không tìm thấy tin nhắn", HttpStatus.NOT_FOUND),
    DISCUSSION_BAD_REFERENCE(1390, "Task được nhắc tới không thuộc dự án này", HttpStatus.BAD_REQUEST),
    DISCUSSION_NOT_AUTHOR(1391, "Chỉ người gửi mới xoá được tin nhắn", HttpStatus.FORBIDDEN),
    DISCUSSION_BODY_REQUIRED(1392, "Tin nhắn không được để trống", HttpStatus.BAD_REQUEST),
    // VX-E01 — an internal brand is the team's own: no portal, no client conversation.
    CRM_INTERNAL_BRAND_NO_PORTAL(1394, "Brand nội bộ không có cổng khách hàng", HttpStatus.CONFLICT),
    CRM_BRAND_HAS_PORTAL_LINKS(1395, "Brand còn link cổng khách đang hoạt động — thu hồi trước khi chuyển sang nội bộ", HttpStatus.CONFLICT),
    // VX-E04 — document review: versions and anchored comments / suggestions.
    DOCUMENT_COMMENT_NOT_FOUND(1396, "Không tìm thấy góp ý", HttpStatus.NOT_FOUND),
    TASK_DOCUMENT_EMPTY(1397, "Tài liệu đang trống — viết nội dung trước khi tạo phiên bản", HttpStatus.BAD_REQUEST),
    DOCUMENT_COMMENT_INVALID(1398, "Góp ý không hợp lệ", HttpStatus.BAD_REQUEST),
    DOCUMENT_COMMENT_NOT_AUTHOR(1399, "Chỉ người viết mới xoá được góp ý này", HttpStatus.FORBIDDEN),
    // VX-E07 — a page anchor only on a PDF version, from 1, never with a timecode, never on a reply.
    REVIEW_COMMENT_PAGE_INVALID(1401, "Trang của bình luận không hợp lệ", HttpStatus.BAD_REQUEST),
    REVIEW_CLIENT_LINK_NOT_ALLOWED(1402, "Quyền nhóm không cho bạn đưa việc này tới khách — nhờ quản trị workspace gửi",
            HttpStatus.FORBIDDEN),
    GUEST_DOWNLOAD_NOT_GRANTED(1403, "Đội ngũ chưa mở tải về cho việc này", HttpStatus.FORBIDDEN),
    // VX-TASK-COLUMN-MENU-001 — cột tự đặt của danh sách task một project (V55).
    TASK_COLUMN_NOT_FOUND(1406, "Không tìm thấy cột", HttpStatus.NOT_FOUND),
    TASK_COLUMN_NAME_TAKEN(1407, "Project này đã có cột trùng tên", HttpStatus.CONFLICT),
    TASK_COLUMN_LIMIT(1408, "Một project tối đa 12 cột tự đặt", HttpStatus.BAD_REQUEST),
    TASK_COLUMN_VALUE_INVALID(1409, "Giá trị không đúng kiểu của cột", HttpStatus.BAD_REQUEST),
    TASK_COLUMN_WRONG_PROJECT(1410, "Cột này không thuộc project của task", HttpStatus.BAD_REQUEST),
    // VX-R14 — một board HQ giới hạn thành viên: nói thẳng "không có quyền" thay vì giả vờ board không tồn tại;
    // cả hai bên đều là người trong cùng agency, và câu trả lời mơ hồ chỉ khiến người ta đi hỏi vòng.
    HQ_BOARD_NO_ACCESS(1405, "Board này chỉ mở cho một số thành viên", HttpStatus.FORBIDDEN),
    CLIENT_REQUIRES_LINK_PASSWORD(1404, "Brand này yêu cầu link khách phải có mật khẩu — đặt mật khẩu mới thay vì gỡ",
            HttpStatus.BAD_REQUEST),
    // BG7 B (OC F2, 2026-09-25) — token MCP. 1416 dùng chung cho "không tồn tại" và "không phải của bạn / không thuộc
    // profile này" — cùng khuôn 404-generic của 1253/1254, không cho dò token của người khác bằng id.
    MCP_TOKEN_NOT_FOUND(1416, "Không tìm thấy token MCP", HttpStatus.NOT_FOUND),
    MCP_TOKEN_LIMIT_REACHED(1417, "Bạn đã có 5 token MCP còn hiệu lực trong profile này — thu hồi bớt trước khi tạo mới", HttpStatus.CONFLICT),
    MCP_TOKEN_EXPIRY_INVALID(1418, "Hạn của token MCP chỉ được là 30, 90 hoặc 365 ngày", HttpStatus.BAD_REQUEST),
    // BG7 E (D-BG7-10/11/14) — chỉ đi ra dưới dạng tool error của /api/mcp, không qua REST.
    MCP_WRITE_SCOPE_REQUIRED(1419, "Token MCP này chỉ đọc — tạo token \"Đọc + ghi\" để dùng tool ghi", HttpStatus.FORBIDDEN),
    MCP_BULK_LIMIT_EXCEEDED(1420, "Qua MCP mỗi lượt chỉ được tối đa 50 task", HttpStatus.BAD_REQUEST),
    MCP_IDEMPOTENCY_IN_PROGRESS(1421, "Lượt tạo task với cùng idempotencyKey đang chạy — đợi vài giây rồi gọi lại",
            HttpStatus.CONFLICT),
    DOCUMENT_SUGGESTION_DECIDE_DENIED(1400, "Chỉ quản trị workspace hoặc người đang được giao mới chấp nhận / từ chối được đề xuất sửa", HttpStatus.FORBIDDEN),
    DISCUSSION_CHANNEL_NOT_FOUND(1393, "Không tìm thấy cuộc trò chuyện", HttpStatus.NOT_FOUND),
    PORTAL_COMMENT_NOT_ALLOWED(1387, "Link này chỉ có quyền xem — không bình luận được", HttpStatus.FORBIDDEN),
    TASK_DOCUMENT_EDIT_DENIED(1386, "Chỉ quản trị workspace hoặc người đang được giao mới sửa được tài liệu", HttpStatus.FORBIDDEN),

    // Loi P1 - Availability - 1253/1254.
    //
    // ⚠️ HAI MA NAY CO Y KHONG PHAN BIET "khong ton tai" voi "cua nguoi khac" - khuon 404-generic
    // da dung khap F02-F04 (`loadTaskForCaller`) va o 1103. Neu tach ra, mot thanh vien se do duoc
    // dong nao TON TAI trong workspace bang cach thu tung id: 404 la khong co, 403 la co nhung
    // khong phai cua minh. Chinh vi the tang service dem SO DONG da xoa thay vi doc row ra roi so.
    SCHEDULE_RULE_NOT_FOUND(1253, "Không tìm thấy lịch định kỳ này", HttpStatus.NOT_FOUND),
    SCHEDULE_EXCEPTION_NOT_FOUND(1254, "Không tìm thấy ngoại lệ lịch này", HttpStatus.NOT_FOUND),

    // 1255/1256 - hai nhanh TU CHOI NGHIEP VU truoc day nem IllegalArgumentException tran.
    // `GlobalExceptionHandler` KHONG co handler cho kieu do ⇒ ca hai roi xuong
    // @ExceptionHandler(Exception.class) ⇒ tra ve **500 INTERNAL_SERVER_ERROR** kem message
    // "Đã có lỗi xảy ra. Vui lòng liên hệ quản trị viên." Tuc hai loi nguoi dung HOAN TOAN co the
    // tu sua lai hien ra nhu su co may chu - va o P1 checklist Giai doan D con danh dau la "khong
    // ra 500". Ca hai nay la ma that de client xu ly duoc.
    SCHEDULE_PAST_DATE_IMMUTABLE(1255, "Không thể sửa lịch của ngày đã qua", HttpStatus.BAD_REQUEST),
    TASK_ASSIGNEE_UNAVAILABLE(1256, "Người được giao đang bận hoặc đã chặn khung giờ này",
            HttpStatus.BAD_REQUEST),

    // Loi P2 - Integrations scan - 1257/1258.
    //
    // 1257: `parseCloudLink` khong nhan ra provider. Ban cu tra ve chuoi "unknown" roi CU THE TIEP -
    // di tim token cua provider ten "unknown", quet no, va tra 200. Mot link go sai chinh ta khong
    // duoc phep trong nhu mot lan quet thanh cong rong.
    INTEGRATION_PROVIDER_UNSUPPORTED(1257,
            "Link không thuộc nhà cung cấp nào được hỗ trợ (Google Drive, Dropbox, Frame.io)",
            HttpStatus.BAD_REQUEST),

    // 1258: `app.integration.mock=false` nhung chua co client HTTP that cho ba provider.
    // **501 NOT_IMPLEMENTED chu khong phai 500**: day la mot tinh nang chua xay, khong phai mot su
    // co. Ban cu tra **200 kem 0 task** - bao thanh cong cho mot viec chua he xay ra, va do la thu
    // nguy hiem hon ca mot loi that: khong ai di dieu tra mot lan chay "thanh cong".
    INTEGRATION_SCAN_NOT_IMPLEMENTED(1258,
            "Chức năng quét thư mục đám mây chưa được cấu hình trên máy chủ này",
            HttpStatus.NOT_IMPLEMENTED),

    // Loi P2 (2) - Google Drive OAuth connect/callback that - 1259/1263.
    //
    // 1259: chu ky/han cua `state` sai. Callback la duong TINH (redirect_uri khong mang path
    // variable), nen workspaceId phai di qua state da ky thay vi path - chu ky sai o day nghia la
    // state bi gia mao hoac da het han (song 10 phut).
    INTEGRATION_OAUTH_STATE_INVALID(1259,
            "Phiên kết nối đã hết hạn hoặc không hợp lệ, vui lòng thử lại", HttpStatus.BAD_REQUEST),

    // 1260: doi `code` lay token that bai o phia Google (code da dung, het han, redirect_uri
    // khong khop voi cai da dang ky trong Google Cloud Console).
    INTEGRATION_OAUTH_EXCHANGE_FAILED(1260,
            "Không thể hoàn tất kết nối với nhà cung cấp, vui lòng thử lại", HttpStatus.BAD_GATEWAY),

    // 1261: khac 1257 (link khong thuoc provider nao) - o day PROVIDER da nhan ra duoc tu link
    // (vd chua "drive.google.com"), nhung khong trich duoc ID thu muc/file tu no bang regex chat.
    INTEGRATION_LINK_FORMAT_INVALID(1261,
            "Không đọc được thư mục/tệp từ liên kết này, kiểm tra lại định dạng link",
            HttpStatus.BAD_REQUEST),

    // 1262: vuot tran 200 file/luot quet (chot voi chu du an 2026-09-08). Tu choi ro rang, KHONG
    // am tham cat bot danh sach - xem CloudScannerImpl.
    INTEGRATION_SCAN_TOO_MANY_FILES(1262,
            "Thư mục có quá nhiều tệp (trên 200), vui lòng chọn một thư mục con nhỏ hơn",
            HttpStatus.BAD_REQUEST),

    // 1263: token het han (expiresAt qua khu hoac Google tra 401) va KHONG co refreshToken de lam
    // moi - token cu tu truoc khi co access_type=offline, hoac da bi revoke phia Google.
    INTEGRATION_TOKEN_EXPIRED_NO_REFRESH(1263,
            "Kết nối đã hết hạn, vui lòng kết nối lại", HttpStatus.BAD_REQUEST),

    // F15 · CRM drag-and-drop (moveClient/reorderClients) — 1264-1266. Không dùng lại
    // CRM_CLIENT_PARENT_NOT_ACTIVE/CRM_CLIENT_DUPLICATE_NAME/CRM_CLIENT_NOT_FOUND_IN_PROFILE (1213-1215)
    // được vì chúng đã có ý nghĩa riêng; ba mã dưới đây là nhánh mới moveClient/reorderClients cần mà
    // createClient không có.

    // moveClient: client đang di chuyển hoặc client đích không ở trạng thái ACTIVE (đã vào thùng rác/đã
    // gộp). Khác CRM_CLIENT_PARENT_NOT_ACTIVE (đó là kiểm PARENT trong createClient) — mã này kiểm chính
    // client đang được thao tác.
    CRM_CLIENT_NOT_ACTIVE(1264, "Khách hàng này không ở trạng thái hoạt động", HttpStatus.BAD_REQUEST),
    // moveClient: đích đến làm hỏng bất biến "cây chỉ sâu một cấp" — tự làm cha của chính nó, đích đến
    // bản thân đã là sub-client (sẽ tạo cháu), hoặc client đang di chuyển đang có con riêng (di chuyển nó
    // sẽ kéo cả cháu theo, cũng phá bất biến đó).
    CRM_CLIENT_INVALID_MOVE_TARGET(1265,
            "Không thể chuyển khách hàng tới vị trí này", HttpStatus.BAD_REQUEST),
    // reorderClients: orderedIds gửi lên không khớp (thiếu/thừa/lẫn id lạ) với đúng tập client gốc ACTIVE
    // hiện tại của caller — chặn ở đây thay vì âm thầm bỏ qua id lạ hoặc để id thiếu mất sortOrder.
    CRM_CLIENT_REORDER_MISMATCH(1266,
            "Danh sách sắp xếp không khớp với danh sách khách hàng gốc hiện tại", HttpStatus.BAD_REQUEST),

    // Lỗi Billing / thuê bao (F17) — Bắt đầu từ 1267 (A2 2026-09-09 kiểm đuôi file: 1266 là mã cuối của CRM).
    // Nguyên tắc chung: các mã 403 BILLING_* KHÔNG phải IDOR — caller đã được verify OWNER trên profile
    // tồn tại thật; chúng nói "bạn có quyền, nhưng gói không cho phép". Mã 404 BILLING_SUBSCRIPTION_NOT_FOUND
    // dùng chung cho "không tồn tại" lẫn "không phải của bạn" (khuôn 1101/1171), chặn dò id.
    BILLING_PLAN_NOT_FOUND(1267, "Gói cước không tồn tại", HttpStatus.NOT_FOUND),
    BILLING_SUBSCRIPTION_NOT_FOUND(1268, "Tổ chức chưa có gói cước", HttpStatus.NOT_FOUND),
    BILLING_SUBSCRIPTION_ALREADY_EXISTS(1269, "Tổ chức đã có gói cước hoặc đang dùng chung gói của tổ chức khác",
            HttpStatus.BAD_REQUEST),
    // D6 / legacy GRACE: hết hiệu lực ⇒ chỉ-đọc graceDays ngày rồi mới LOCKED. Message hiển thị thẳng cho người dùng.
    BILLING_READ_ONLY(1270,
            "Gói của tổ chức đã hết hạn — dữ liệu đang ở chế độ chỉ-đọc. Gia hạn trong mục \"Gói cước\" để tiếp tục làm việc",
            HttpStatus.FORBIDDEN),
    BILLING_LOCKED(1271,
            "Tổ chức chưa có gói sử dụng. Vào mục \"Gói cước\" để chọn gói hoặc nhập mã", HttpStatus.FORBIDDEN),
    BILLING_FEATURE_NOT_IN_PLAN(1272, "Tính năng này thuộc gói cao hơn. Nâng cấp trong mục \"Gói cước\"",
            HttpStatus.FORBIDDEN),
    BILLING_SEAT_CAP_EXCEEDED(1273, "Tổ chức đã dùng hết số ghế của gói. Mua thêm ghế hoặc nâng gói",
            HttpStatus.FORBIDDEN),
    BILLING_STORAGE_CAP_EXCEEDED(1274, "Tổ chức đã dùng hết dung lượng của gói. Xoá bớt video cũ hoặc nâng gói",
            HttpStatus.FORBIDDEN),
    BILLING_INVOICE_QUOTA_EXCEEDED(1275, "Đã đạt số hoá đơn tối đa trong tháng của gói", HttpStatus.FORBIDDEN),
    BILLING_PORTAL_CLIENT_QUOTA_EXCEEDED(1276, "Đã đạt số khách hàng có cổng tối đa của gói", HttpStatus.FORBIDDEN),
    // Q-A2-3: pool 1/3/5 — kiểm lúc GẮN profile, và lúc KHÔI PHỤC profile từ thùng rác (đường vòng).
    BILLING_POOL_FULL(1277, "Gói này đã dùng hết số tổ chức được phép dùng chung", HttpStatus.BAD_REQUEST),
    BILLING_PROFILE_ALREADY_IN_POOL(1278, "Tổ chức này đang dùng chung một gói khác", HttpStatus.BAD_REQUEST),
    // Một mã cho MỌI lý do code không dùng được (không tồn tại / thu hồi / hết lượt / hết hạn nhập) — chặn dò code.
    BILLING_CODE_INVALID(1279, "Mã không hợp lệ hoặc đã hết hiệu lực", HttpStatus.BAD_REQUEST),
    BILLING_CODE_ALREADY_REDEEMED(1280, "Tổ chức đã dùng mã này rồi", HttpStatus.BAD_REQUEST),
    BILLING_INVALID_PLAN_CHANGE(1281, "Không thể đổi sang gói này ở trạng thái hiện tại", HttpStatus.BAD_REQUEST),
    // Chữ ký sai ⇒ từ chối, KHÔNG log-rồi-cho-qua (Giai đoạn C1). 401 như Mux (MuxWebhookController).
    BILLING_WEBHOOK_SIGNATURE_INVALID(1282, "Chữ ký webhook không hợp lệ", HttpStatus.UNAUTHORIZED),
    // Cổng lỗi/timeout khi tạo checkout — không lộ chi tiết nội bộ, cùng khuôn PORTAL_INVOICE_PDF_RENDER_FAILED.
    BILLING_GATEWAY_ERROR(1283, "Không kết nối được cổng thanh toán, vui lòng thử lại sau", HttpStatus.BAD_GATEWAY),
    // 2026-09-10 — id giá nay nằm trong bảng Plan (V20), không còn trong env: gói chưa được admin nối với
    // catalog thì DỪNG Ở ĐÂY, không đi ra Paddle với một id rỗng rồi ăn một 400 khó đọc.
    BILLING_PLAN_NOT_CONFIGURED(1284, "Gói này chưa được cấu hình giá. Liên hệ quản trị viên.",
            HttpStatus.CONFLICT),
    // Admin trỏ gói sang một price id mà Paddle không có (gõ sai / price đã bị archive).
    BILLING_PRICE_NOT_FOUND(1285, "Không tìm thấy dòng giá này trong catalog cổng thanh toán",
            HttpStatus.BAD_REQUEST),
    // Trỏ ô "giá tháng" sang một price id chu kỳ NĂM (hoặc ngược lại) = bán gói năm với giá tháng. Không có
    // thứ gì khác trong hệ bắt được ca này, nên nó phải chết ngay lúc admin bấm lưu.
    BILLING_PRICE_INTERVAL_MISMATCH(1286, "Chu kỳ của dòng giá không khớp ô đang cấu hình",
            HttpStatus.BAD_REQUEST),

    // ---- RV Giai đoạn C (2026-09-10) — hành động F07 còn thiếu. Xem RV_REVIEW_COMPLETION_CHECKLIST.md ----
    // C1 feedback-done (state F07 "F8 markFeedbackDone (admin chốt phiên feedback)"). TaskTransitionGuard KHÔNG chặn
    // assignee khi đích là A3 (A3 không thuộc CLIENT_FACING/TERMINAL), nên luật admin-only phải có mã riêng.
    REVIEW_FEEDBACK_ADMIN_ONLY(1287, "Chỉ người quản lý mới chốt được phiên feedback", HttpStatus.FORBIDDEN),
    REVIEW_TASK_NOT_READY_FOR_FEEDBACK(1288,
            "Chỉ mở được phiên feedback khi task ở \"Đã nộp video (nội bộ)\" hoặc \"Đã sửa feedback (nội bộ)\"",
            HttpStatus.CONFLICT),
    // C2 confirm-complete. 1290 là luật MỚI so với code hệ cũ: Q-RV-9 chốt theo state diagram (chỉ từ A2/A5).
    REVIEW_TASK_NOT_APPROVED_FOR_COMPLETION(1289, "Chưa có bản dựng nào ở trạng thái duyệt cho task này",
            HttpStatus.CONFLICT),
    REVIEW_TASK_NOT_READY_TO_COMPLETE(1290, "Task chưa ở trạng thái có thể xác nhận Hoàn tất", HttpStatus.CONFLICT),
    // C3 PUT asset status.
    REVIEW_ASSET_STATUS_INVALID(1291, "Trạng thái không hợp lệ", HttpStatus.BAD_REQUEST),
    REVIEW_ASSET_ROW_VERSION_MISMATCH(1292, "Asset đã bị thay đổi. Tải lại rồi thử lại", HttpStatus.CONFLICT),
    // C4 resolve — hệ cũ trả 404 cho reply (comments.ts setResolved).
    REVIEW_COMMENT_REPLY_NOT_RESOLVABLE(1293, "Reply không thể resolve riêng", HttpStatus.NOT_FOUND),

    // ---- RV Giai đoạn D (2026-09-11) — comment đầy đủ phía nhân viên. Xem RV_REVIEW_COMPLETION_CHECKLIST.md ----
    // D3 tạo comment — F07 sequence msg#11 "[Body + annotation + attachment đều rỗng, hoặc startFrame ngoài phạm vi]".
    REVIEW_COMMENT_EMPTY(1294, "Comment phải có nội dung, ghi chú vẽ hoặc ảnh đính kèm", HttpStatus.BAD_REQUEST),
    REVIEW_COMMENT_TIMECODE_OUT_OF_RANGE(1295, "Mốc thời gian nằm ngoài độ dài video", HttpStatus.BAD_REQUEST),
    // RV-4: cha phải sống, cùng version, là comment gốc (ERD "reply 1 cấp"). Khách còn phải: cha không phải comment nội bộ.
    REVIEW_COMMENT_PARENT_INVALID(1296, "Comment gốc không hợp lệ", HttpStatus.BAD_REQUEST),
    // D3/D6 ảnh đính kèm.
    REVIEW_ATTACHMENT_NOT_UPLOADED(1297, "Ảnh đính kèm chưa được tải lên", HttpStatus.BAD_REQUEST),
    REVIEW_ATTACHMENT_TOO_LARGE(1298, "Ảnh đính kèm vượt quá 10MB", HttpStatus.PAYLOAD_TOO_LARGE),
    REVIEW_ATTACHMENT_NOT_IMAGE(1299, "Chỉ đính kèm được ảnh (JPEG, PNG, WebP, GIF) hoặc ghi âm (WebM, Ogg, M4A, MP3, WAV)",
            HttpStatus.BAD_REQUEST),
    REVIEW_ATTACHMENT_ALREADY_CLAIMED(1300, "Ảnh đính kèm này đã được gắn vào một comment khác", HttpStatus.CONFLICT),
    // D4 sửa/xoá.
    REVIEW_COMMENT_NOT_AUTHOR(1301, "Chỉ tác giả được sửa comment này", HttpStatus.FORBIDDEN),
    REVIEW_COMMENT_DELETE_FORBIDDEN(1302, "Không có quyền xoá comment này", HttpStatus.FORBIDDEN),
    // D5 reaction.
    REVIEW_REACTION_EMOJI_INVALID(1303, "Emoji không hợp lệ", HttpStatus.BAD_REQUEST),

    // ---- RV Giai đoạn E (2026-09-11) — phía khách còn thiếu. Xem RV_REVIEW_COMPLETION_CHECKLIST.md ----
    // E2: khách chỉ sửa/xoá comment của chính phiên mình. 403 chứ không 404: comment công khai, khách vốn nhìn thấy nó.
    GUEST_COMMENT_NOT_OWNER(1304, "Bạn chỉ sửa hoặc xoá được bình luận của chính mình", HttpStatus.FORBIDDEN),
    // E3: hai cờ của ShareLink lần đầu có endpoint để gate (javadoc ReviewPlaybackServiceImpl.issueGuestTicket).
    GUEST_DOWNLOAD_DISABLED(1305, "Link này không cho phép tải xuống", HttpStatus.FORBIDDEN),
    GUEST_DOWNLOAD_NOT_APPROVED(1306, "Chỉ tải được sau khi bản này đã được duyệt", HttpStatus.FORBIDDEN),
    // E4: view-url chỉ cho ảnh; video xem bằng vé playback.
    REVIEW_VIEW_URL_NOT_IMAGE(1307, "Chỉ ảnh mới có view-url; video xem qua vé playback", HttpStatus.BAD_REQUEST),

    // ---- RV Giai đoạn F (2026-09-11) — CRUD share link /r/ cho nhân viên. Xem RV_REVIEW_COMPLETION_CHECKLIST.md ----
    // F1/F3: một mã cho "không có", "của workspace khác", "không phải thành viên" và "asset không nằm trong workspace" —
    // IDOR-generic như ReviewAccessGuard: caller chưa chứng minh gì thì không được biết id có tồn tại hay không.
    REVIEW_SHARE_NOT_FOUND(1308, "Link chia sẻ không tồn tại", HttpStatus.NOT_FOUND),
    // F4/F5: sửa/thu hồi là việc của admin workspace (spec v2 W1 fix: không còn "người tạo" — editor tạo được link khách
    // qua approve-send/Copy link rồi mở lại một link V7 đã thu hồi). 403 chứ không 404, như trước.
    REVIEW_SHARE_FORBIDDEN(1309, "Chỉ quản trị viên mới sửa được link này", HttpStatus.FORBIDDEN),
    REVIEW_SHARE_ROW_VERSION_MISMATCH(1310, "Link đã bị thay đổi. Tải lại rồi thử lại", HttpStatus.CONFLICT),
    // F2: cùng lý lẽ 1228 — con trỏ rác là 400, không im lặng quay về trang đầu.
    REVIEW_SHARE_CURSOR_INVALID(1311, "Con trỏ phân trang không hợp lệ", HttpStatus.BAD_REQUEST),
    REVIEW_SHARE_EXPIRES_IN_PAST(1312, "Hạn của link phải ở tương lai", HttpStatus.BAD_REQUEST),
    // D-RV-8: trim rồi 4–72 ký tự trước khi băm — cùng biên với mật khẩu tài khoản.
    REVIEW_SHARE_PASSWORD_INVALID(1313, "Mật khẩu link phải từ 4 đến 72 ký tự", HttpStatus.BAD_REQUEST),

    // ---- RV Giai đoạn G (2026-09-11) — File Explorer I: cây + thư mục. Xem RV_REVIEW_COMPLETION_CHECKLIST.md ----
    // Một mã cho "không có", "trong thùng rác", "của workspace khác" và "không phải thành viên" — cùng lý lẽ 1308.
    REVIEW_FOLDER_NOT_FOUND(1314, "Thư mục hoặc tệp không tồn tại", HttpStatus.NOT_FOUND),
    REVIEW_FOLDER_NAME_INVALID(1315, "Tên phải từ 1 đến 255 ký tự và không chứa dấu /", HttpStatus.BAD_REQUEST),
    // Q-RV-13: tạo mới thì tự thêm " (n)"; đổi tên / di chuyển / ungroup va tên thì báo, không lặng lẽ đổi tên người dùng gõ.
    REVIEW_FOLDER_NAME_CONFLICT(1316, "Đã có mục cùng tên ở thư mục đích", HttpStatus.CONFLICT),
    REVIEW_FOLDER_ROW_VERSION_MISMATCH(1317, "Mục đã bị thay đổi. Tải lại rồi thử lại", HttpStatus.CONFLICT),
    REVIEW_FOLDER_MAX_DEPTH(1318, "Thư mục lồng quá 20 cấp", HttpStatus.BAD_REQUEST),
    REVIEW_FOLDER_CYCLE(1319, "Không thể chuyển thư mục vào chính nó hoặc thư mục con của nó", HttpStatus.BAD_REQUEST),
    // Gốc của workspace (systemKey ≠ null) — cùng lý lẽ P6-19: upload tra gốc theo systemKey toàn cục.
    REVIEW_FOLDER_SYSTEM(1320, "Không thể đổi tên, di chuyển hay gỡ nhóm thư mục gốc", HttpStatus.CONFLICT),
    // G2: không cắt im lặng — một cây thiếu nhánh trông y hệt một cây đầy đủ.
    REVIEW_TREE_TOO_LARGE(1321, "Cây thư mục quá lớn để tải một lần (tối đa 2000 thư mục)", HttpStatus.BAD_REQUEST),
    REVIEW_CHILDREN_CURSOR_INVALID(1322, "Con trỏ phân trang không hợp lệ", HttpStatus.BAD_REQUEST),
    // G7 ungroup xoá cứng hàng thư mục: con (kể cả trong thùng rác) giữ FK RESTRICT; mục share link giữ FK CASCADE.
    REVIEW_UNGROUP_HAS_SUBFOLDERS(1323, "Thư mục còn thư mục con (kể cả trong thùng rác)", HttpStatus.CONFLICT),
    REVIEW_UNGROUP_SHARED(1324, "Thư mục đang nằm trong một link chia sẻ", HttpStatus.CONFLICT),
    REVIEW_UNGROUP_FORBIDDEN(1325, "Chỉ người tạo thư mục hoặc quản trị viên mới gỡ nhóm được", HttpStatus.FORBIDDEN),
    REVIEW_GROUP_INVALID_SELECTION(1326, "Cần ít nhất 2 tệp khác nhau trong cùng một thư mục", HttpStatus.BAD_REQUEST),

    // ---- RV Giai đoạn H (2026-09-11) — File Explorer II: asset, version, tải về. Xem RV_REVIEW_COMPLETION_CHECKLIST.md ----
    // H2: đích upload là folderId HOẶC assetId, chỉ trên C1 và không kèm taskId (task đi theo thư mục / asset đích).
    REVIEW_UPLOAD_TARGET_INVALID(1327, "Chỉ chọn một đích upload (thư mục hoặc tệp) và không kèm task", HttpStatus.BAD_REQUEST),
    // H2: một chồng version chỉ chứa một loại media — player của asset chọn theo mediaKind.
    REVIEW_UPLOAD_MEDIA_KIND_MISMATCH(1328, "Version mới phải cùng loại (video hoặc ảnh) với tệp đích", HttpStatus.CONFLICT),
    REVIEW_FOLDER_BATCH_TOO_LARGE(1329, "Mỗi lượt tạo tối đa 250 đường dẫn thư mục", HttpStatus.BAD_REQUEST),
    // H4/H5: version đang upload / đang nén — xoá, tách, gộp nó thì driveCompletion/applyReady trỏ head vào asset đã đổi dưới chân.
    REVIEW_VERSION_BUSY(1330, "Version đang tải lên hoặc đang xử lý — chờ xong (hoặc huỷ upload) rồi thử lại", HttpStatus.CONFLICT),
    // H5 tách: asset chỉ còn đúng version này — tách ra là để lại một asset rỗng.
    REVIEW_VERSION_LAST_IN_STACK(1331, "Tệp chỉ còn một version — không có gì để tách", HttpStatus.CONFLICT),
    // H5 gộp: cùng một asset, khác loại media, hoặc nguồn thuộc task khác (task không được mất asset review trong im lặng).
    REVIEW_STACK_INVALID(1332, "Không gộp được: phải là hai tệp khác nhau, cùng loại media và không thuộc task khác", HttpStatus.BAD_REQUEST),
    // H5 gộp xoá cứng nguồn ⇒ ShareLinkItem CASCADE ⇒ link khách của nguồn chết im lặng. Khuôn 1324 của ungroup.
    REVIEW_STACK_SOURCE_SHARED(1333, "Tệp nguồn đang nằm trong một link chia sẻ — gỡ khỏi link trước khi gộp", HttpStatus.CONFLICT),
    // H6: một lượt copy chèn trong MỘT transaction dưới khoá cây — trần số hàng (thư mục + tệp) mới, không cắt im lặng.
    REVIEW_COPY_TOO_LARGE(1334, "Mỗi lượt sao chép tối đa 500 thư mục và tệp", HttpStatus.BAD_REQUEST),
    // H7: không cắt im lặng (§6 — hệ cũ cắt ở 1000 và zip thiếu tệp mà không ai biết).
    REVIEW_MANIFEST_TOO_LARGE(1335, "Thư mục có hơn 1000 tệp — hãy tải từng thư mục con", HttpStatus.BAD_REQUEST),
    // H4: khôi phục một version lẻ khi chính asset của nó đang ở thùng rác (xoá ở lượt khác) — khôi phục asset trước.
    REVIEW_TRASH_VERSION_ASSET_DELETED(1336, "Tệp của version này đang trong thùng rác — khôi phục tệp trước", HttpStatus.CONFLICT),

    // ---- CRM "Receive requests" switch (V22, Client.acceptsRequests) ----
    // 403 not 404: the caller already holds a valid, in-scope token (the scope guard runs first), so there's
    // no token-probing concern — same reasoning as the PORTAL_PASSPHRASE_* exception to uniform failure.
    // 1337, không phải 1327 như trên nhánh gốc: RV Giai đoạn H đã lấy 1327–1336 (lúc merge 2026-09-12).
    PORTAL_REQUESTS_DISABLED(1337, "Khách hàng này hiện không nhận yêu cầu mới", HttpStatus.FORBIDDEN),

    // Audit 2026-09-12: đối xứng cấp Workspace của PROFILE_TARGET_OUTRANKS_CALLER (1124) — workspace ADMIN hạ role
    // hoặc gỡ một OWNER. Caller đã chứng minh ADMIN+ trên workspace có thật nên lộ lý do là hợp lệ, không phải IDOR.
    WORKSPACE_TARGET_OUTRANKS_CALLER(1338, "Không thể thao tác lên thành viên có quyền cao hơn bạn", HttpStatus.FORBIDDEN),
    // Status automation v2 (spec 7.3, T5): số ngày chờ trước khi nhắc là số nguyên 1..30. Kiểm ở service để API và MCP cùng luật.
    WORKSPACE_SETTINGS_IDLE_DAYS_INVALID(1520, "Số ngày chờ trước khi nhắc phải là số nguyên từ 1 đến 30", HttpStatus.BAD_REQUEST),

    // AF A1.1 (OPEN_ITEMS N43 (1), D-AF-1): complete so kích thước thật trên R2 với sizeBytes đã khai ở initiate — quota
    // "đặt chỗ" theo số khai, presigned PUT không ký Content-Length, nên đây là chỗ duy nhất kiểm lời hứa ấy. 400 chứ không
    // 409: phiên không "đổi trạng thái", mà chính dữ liệu client gửi lên sai; object đã bị xoá, version FAILED, phải tải lại.
    REVIEW_UPLOAD_SIZE_MISMATCH(1339, "Kích thước tệp trên kho không khớp số đã khai báo — upload bị huỷ, hãy tải lại", HttpStatus.BAD_REQUEST),

    // AF A1.7 (OPEN_ITEMS N43 (4), Q-AF-5 = (a)): dùng thử một lần cho mỗi NGƯỜI (user OWNER), không phải mỗi profile —
    // đối xứng 1269 (profile này đã có thuê bao). 400 như 1269.
    BILLING_TRIAL_ALREADY_USED(1340, "Tài khoản của bạn đã dùng thử một lần rồi — mỗi người chỉ được dùng thử một gói", HttpStatus.BAD_REQUEST),

    // AF C3 (OPEN_ITEMS N45 (2), Q-AF-4 = (a)): link khách TẮT tải chỉ được nhận bản preview của ảnh, không bao giờ bản gốc. 409 như
    // 1152 ("có thật, chưa tới lúc"): 1341 = preview đang được tạo, thử lại sau vài giây; 1342 = không tạo được (quá trần 100 MB /
    // số điểm ảnh, hoặc ảnh hỏng) — studio muốn khách xem thì bật tải cho link.
    REVIEW_PREVIEW_PENDING(1341, "Ảnh đang được chuẩn bị bản xem trước — vui lòng thử lại sau ít giây", HttpStatus.CONFLICT),
    REVIEW_PREVIEW_UNAVAILABLE(1342, "Ảnh quá lớn hoặc không xử lý được để xem trước — hãy nhờ studio bật tải xuống cho link này", HttpStatus.CONFLICT),

    // AF D2/D3 (OPEN_ITEMS N48 (1)): Profile role chỉ đổi giữa ADMIN và USER; người nhận quyền sở hữu phải đang là ADMIN/USER. OWNER,
    // CLIENT và chính người gọi đều rơi vào đây. 400 như 1123 — caller đã chứng minh là Profile OWNER nên lộ lý do là hợp lệ.
    PROFILE_ROLE_CHANGE_NOT_ALLOWED(1343, "Chỉ đổi được giữa ADMIN và USER — không áp dụng cho OWNER, CLIENT hay chính bạn", HttpStatus.BAD_REQUEST),
    // AF D2/D3/D5 (D-AF-16): CAS trên ProfileAccess đếm 0 — một thao tác khác vừa đổi quyền của đúng người này (vd. hai lượt chuyển
    // quyền sở hữu song song). Tên chung vì cả ba đường dùng. 409 như INVITATION_RACE_CONFLICT.
    PROFILE_MEMBERSHIP_CONFLICT(1344, "Quyền thành viên vừa được thay đổi bởi một thao tác khác — tải lại trang rồi thử lại", HttpStatus.CONFLICT),

    // AF E2/E3 (OPEN_ITEMS N48 (2), Q-AF-1 = (a)): ADMIN hệ thống không khoá được một ADMIN — gồm chính mình, vì người gọi luôn là
    // ADMIN. 403; caller đã chứng minh là ADMIN hệ thống nên nói rõ lý do là hợp lệ, không phải oracle.
    USER_ADMIN_TARGET_PROTECTED(1345, "Không thể khoá tài khoản quản trị viên hệ thống, kể cả chính bạn", HttpStatus.FORBIDDEN),
    // AF E2 (D-AF-17): hàng bị khoá ngoài endpoint (vd. script hệ cũ) không có roleBeforeLock — admin phải chọn USER hoặc CLIENT.
    USER_UNLOCK_ROLE_REQUIRED(1346, "Không biết vai trò trước khi khoá của tài khoản này — hãy chọn USER hoặc CLIENT", HttpStatus.BAD_REQUEST),
    // AF E2: đích đang khoá (hệ cũ user-actions.ts:515 "reactivate trước") hoặc không có email để nhận OTP. 409 như 1341: "có thật,
    // chưa tới lúc".
    USER_PASSWORD_RESET_UNAVAILABLE(1347, "Không gửi được mã đặt lại mật khẩu: tài khoản đang bị khoá hoặc chưa có email", HttpStatus.CONFLICT),

    // AF F4 (AF-16, Q-AF-8 = (a)): assignee của task đã được trả lương kỳ này (Payroll PAID) ⇒ không sửa được số tiền của task đó, ở cả
    // PATCH lẻ lẫn bulk/update. Khoá cả kỳ dùng lại PAYROLL_CYCLE_LOCKED (1197). 400 như 1197.
    TASK_CURRENCY_UNSUPPORTED(1511, "Đơn vị tiền này chưa được hỗ trợ — chọn VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP hoặc CNY", HttpStatus.BAD_REQUEST),
    // V65: tiền nhận lương của một thành viên — cùng danh sách common.fx.BillingCurrency với tiền của task.
    PAYROLL_CURRENCY_UNSUPPORTED(1512, "Không trả lương được bằng đơn vị tiền này — chọn VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP hoặc CNY", HttpStatus.BAD_REQUEST),
    TASK_ASSIGNEE_ALREADY_PAID(1348, "Nhân sự của task này đã được trả lương kỳ này — không sửa được số tiền", HttpStatus.BAD_REQUEST),

    // ---- AF G (N48 (4)): bảng giá PricingRule + mẫu giá PriceTemplate của màn Velox ----
    // G3-IDOR: id lạ và id thuộc workspace khác trả CÙNG mã + CÙNG body (tìm theo id + workspaceId đường dẫn).
    PRICING_RULE_NOT_FOUND(1349, "Bảng giá không tồn tại", HttpStatus.NOT_FOUND),
    // D-AF-29: một parser cho cả validate lẫn tính giá; lý do cụ thể đi kèm trong message (AppException(code, detail)).
    PRICING_RULE_CONFIG_INVALID(1350, "Cấu hình bảng giá không hợp lệ", HttpStatus.BAD_REQUEST),
    // D-AF-32: partial unique index V27 bắt hai lượt đặt default song song — bên thua nhận 409, tải lại rồi thử lại.
    PRICING_RULE_DEFAULT_CONFLICT(1351, "Vừa có người đặt bảng giá mặc định khác — tải lại rồi thử lại", HttpStatus.CONFLICT),
    PRICE_TEMPLATE_NOT_FOUND(1352, "Mẫu giá không tồn tại", HttpStatus.NOT_FOUND),
    // D-AF-34: trần 15 mẫu giá mỗi workspace của hệ cũ, giữ bằng advisory lock theo workspace.
    PRICE_TEMPLATE_LIMIT_REACHED(1353, "Mỗi workspace tối đa 15 mẫu giá", HttpStatus.BAD_REQUEST),
    // D-AF-33: per_minute/tiered_duration cần độ dài video > 0 — hệ cũ trả tier đầu/0 im lặng khi Dropbox không trả độ dài.
    PRICING_QUOTE_DURATION_REQUIRED(1354, "Bảng giá này cần độ dài video (durationSeconds > 0) để tính", HttpStatus.BAD_REQUEST),

    // ---- BG5 · xuất XLSX backup task theo tháng (2026-09-15, BG_PRICING_TABLE_CHECKLIST §2.3) ----------------------
    // D-BG-10: thiếu ?month và tên workspace không có "M/YYYY" — hệ cũ trả 400 chữ thường, đây là mã riêng để FE nhắc nhập tháng.
    EXPORT_MONTH_UNRESOLVED(1359, "Không xác định được tháng cần xuất — truyền ?month=YYYY-MM", HttpStatus.BAD_REQUEST),
    // D-BG-13: file dựng trong bộ nhớ; trần mềm 20 000 hàng để không OOM VPS 2GB (Neon: 1311 task toàn hệ thống).
    EXPORT_TOO_LARGE(1360, "Workspace có quá nhiều task để xuất một lần (tối đa 20 000)", HttpStatus.BAD_REQUEST),

    // ---- OC · code còn mở (2026-09-17, OC_OPEN_CODE_CHECKLIST) ------------------------------------------------------
    // OC A6 (OPEN_ITEMS N47-9): trước đây chỉ @NotBlank ⇒ chuỗi rác được lưu rồi nổ 500 ở isAvailable mỗi lần giao việc.
    SCHEDULE_TIME_INVALID(1361, "Giờ (HH:mm) hoặc múi giờ của lịch không hợp lệ", HttpStatus.BAD_REQUEST),
    // OC B3 (OPEN_ITEMS N47-7, Q-OC-3 = b): recordPayment kèm invoiceId không thuộc (workspace, client) — trước đây lưu nguyên
    // id lạ vào sổ và báo thành công. Một mã cho "không tồn tại" lẫn "của workspace/khách khác" (không thành máy dò).
    FINANCE_INVOICE_NOT_FOUND(1362, "Hoá đơn không tồn tại cho khách hàng này trong workspace", HttpStatus.NOT_FOUND);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    ErrorCode(int code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }
}
