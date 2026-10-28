package xyz.hustlytasker.user;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P8 Giai đoạn B — {@code GET /api/v1/users/me} nở ra (B1) và {@code PATCH /api/v1/users/me} (B2–B5).
 *
 * <h2>Vì sao là test tích hợp chứ không Mockito</h2>
 * Ba trong số những thứ giai đoạn này phải chứng minh nằm NGOÀI tầm một unit test:
 * {@code @Valid} chỉ chạy khi có MVC thật (B3), {@code AuditPortAdapter} (OC D11, trước là {@code UserAuditPortAdapter}) chỉ được nối qua
 * context Spring thật (B4), và điều B5 muốn ghim — <i>không có tham số nào để trỏ sang người
 * khác</i> — là một mệnh đề về BIÊN GIỚI HTTP, không phải về method. Gọi thẳng
 * {@code userService.updateMyProfile(idCuaB, ...)} trong một unit test sẽ sửa được B ngay, và test
 * đó sẽ "chứng minh" đúng điều ngược lại với sự thật. Cùng bài học {@code F01-12}.
 */
class UserProfileUpdateIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;

    private User newUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    // ─────────────────────────────────────────────────────────── B2 · ghi được

    @Test
    void updateMyProfile_writesNicknameAndPhone_andGetMeReadsThemBack() throws Exception {
        User user = newUser("b2_write");

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"Phuoc\",\"phoneNumber\":\"0912 345 678\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("Phuoc"))
                .andExpect(jsonPath("$.data.phoneNumber").value("0912 345 678"));

        // Response của chính lượt PATCH đọc từ entity vừa lưu; GET /me là lượt đọc ĐỘC LẬP, đi qua
        // JwtAuthenticationFilter load lại từ DB — nó mới chứng minh dữ liệu đã thật sự nằm trong bảng.
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("Phuoc"))
                .andExpect(jsonPath("$.data.phoneNumber").value("0912 345 678"));

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertEquals("Phuoc", stored.getNickname());
        assertEquals("0912 345 678", stored.getPhoneNumber());
    }

    /**
     * B2 — ngữ nghĩa {@code data.nickname || null} của hệ cũ ({@code profile-actions.ts:206-207}).
     * Ô trống trên form phải XOÁ giá trị, và phải xoá về {@code null} chứ không phải chuỗi rỗng —
     * hai thứ mà mọi câu {@code IS NULL} phía sau đọc khác nhau.
     */
    @Test
    void updateMyProfile_withBlankValues_clearsThemToNullNotEmptyString() throws Exception {
        User user = newUser("b2_clear");
        user.setNickname("cu");
        user.setPhoneNumber("0900000000");
        userRepository.save(user);

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"\",\"phoneNumber\":\"\"}"))
                .andExpect(status().isOk());

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertNull(stored.getNickname(), "chuoi rong phai quy ve null, khong luu empty string");
        assertNull(stored.getPhoneNumber(), "chuoi rong phai quy ve null, khong luu empty string");
    }

    /** B2 — ghi đè vô điều kiện: trường vắng mặt trong thân request bị XOÁ, không phải giữ nguyên. */
    @Test
    void updateMyProfile_withFieldOmitted_clearsIt_matchingLegacyOverwriteSemantics() throws Exception {
        User user = newUser("b2_omit");
        user.setPhoneNumber("0900000000");
        userRepository.save(user);

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"chi co nickname\"}"))
                .andExpect(status().isOk());

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertEquals("chi co nickname", stored.getNickname());
        assertNull(stored.getPhoneNumber(),
                "he cu ghi ca hai cot moi luot, khong kiem undefined — giu nguyen hanh vi do");
    }

    // ─────────────────────────────────────────────────────────── B3 · validation

    @Test
    void updateMyProfile_withOverlongNickname_isRejected() throws Exception {
        User user = newUser("b3_long");

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"" + "x".repeat(101) + "\"}"))
                .andExpect(status().isBadRequest());

        assertNull(userRepository.findById(user.getId()).orElseThrow().getNickname());
    }

    /**
     * B3 ⚠️ — test này ghim một điều KHÔNG được làm, chứ không phải một tính năng. Hệ cũ không
     * kiểm định dạng số điện thoại ({@code ProfileForm.tsx:139} chỉ đặt {@code type="tel"}, không
     * validate gì), nên những giá trị dưới đây đang lưu được hôm nay. Thêm một regex sẽ từ chối
     * chúng — tức SIẾT hành vi người dùng, §1.1 cấm. Nếu ai đó thêm ràng buộc định dạng, test này
     * đỏ trước khi người dùng phát hiện.
     */
    @Test
    void updateMyProfile_acceptsPhoneFormatsLegacyAllowed_noFormatConstraintAdded() throws Exception {
        for (String phone : List.of("+84 912 345 678", "0912.345.678", "(028) 3822 1234 ext 5", "lien he Zalo")) {
            User user = newUser("b3_fmt");
            mockMvc.perform(patch("/api/v1/users/me")
                            .with(csrf()).header("Authorization", bearerFor(user))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"phoneNumber\":\"" + phone + "\"}"))
                    .andExpect(status().isOk());
            assertEquals(phone, userRepository.findById(user.getId()).orElseThrow().getPhoneNumber());
        }
    }

    // ─────────────────────────────────────────────────────────── B4 · audit

    @Test
    void updateMyProfile_writesOneAuditRow_withBothTenantAxesNull() throws Exception {
        User user = newUser("b4_audit");

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"co audit\"}"))
                .andExpect(status().isOk());

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(r -> user.getId().equals(r.getTargetId()))
                .toList();

        assertEquals(1, rows.size(), "dung mot dong cho mot luot sua ho so");
        AuditLog row = rows.get(0);
        assertEquals("user.profile_updated", row.getAction());
        assertEquals("User", row.getTargetType());
        assertEquals(user.getId(), row.getActorUserId());
        assertNull(row.getWorkspaceId(), "sua ho so ca nhan khong thuoc workspace nao");
        assertNull(row.getProfileId(),
                "cung khong thuoc profile nao — nguoi dung co the o nhieu profile cung luc");
    }

    // ─────────────────────────────────────────────────────────── B5 · IDOR

    /**
     * B5 — D3 / msg#4 (<i>"bỏ qua userId từ client - chống IDOR"</i>). Hệ cũ từng nhận
     * {@code userId} rồi ghi vào đúng hàng đó: bất kỳ ai cũng sửa được hồ sơ của bất kỳ ai
     * ({@code profile-actions.ts:190-193}). Bản port không chỉ BỎ QUA tham số — nó không có tham
     * số nào để bỏ qua.
     *
     * <p>Test vì thế phải ném vào đúng những cái tên mà kẻ tấn công sẽ thử, rồi chứng minh nạn
     * nhân không suy suyển. Nếu ai đó sau này thêm một trường định danh vào
     * {@code UpdateMyProfileRequest} và bind nó, dòng {@code assertEquals} bên dưới đỏ ngay.
     */
    @Test
    void updateMyProfile_cannotTouchAnotherUser_evenWhenBodyCarriesTheirId() throws Exception {
        User attacker = newUser("b5_attacker");
        User victim = newUser("b5_victim");
        victim.setNickname("nan nhan");
        victim.setPhoneNumber("0999999999");
        userRepository.save(victim);

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(attacker))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"" + victim.getId() + "\","
                                + "\"userId\":\"" + victim.getId() + "\","
                                + "\"username\":\"" + victim.getUsername() + "\","
                                + "\"nickname\":\"bi chiem\",\"phoneNumber\":\"0000000000\"}"))
                .andExpect(status().isOk());

        User victimAfter = userRepository.findById(victim.getId()).orElseThrow();
        assertEquals("nan nhan", victimAfter.getNickname(), "ho so nan nhan KHONG duoc doi");
        assertEquals("0999999999", victimAfter.getPhoneNumber(), "ho so nan nhan KHONG duoc doi");

        // Và lượt ghi đã rơi đúng vào chính kẻ gọi — không phải rơi vào hư không.
        User attackerAfter = userRepository.findById(attacker.getId()).orElseThrow();
        assertEquals("bi chiem", attackerAfter.getNickname());
    }

    /**
     * B5 — {@code email} và {@code username} không sửa được ở đây. Đổi email phải đi luồng OTP
     * riêng: ghi thẳng sẽ cho phép nhận email của nạn nhân rồi cướp luồng đặt lại mật khẩu
     * ({@code profile-actions.ts:208-212}, "AUDIT HT-013 fix").
     */
    @Test
    void updateMyProfile_cannotChangeEmailOrUsername() throws Exception {
        User user = newUser("b5_email");
        String originalEmail = user.getEmail();
        String originalUsername = user.getUsername();

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"attacker@evil.example\","
                                + "\"username\":\"stolen\",\"nickname\":\"n\"}"))
                .andExpect(status().isOk());

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertEquals(originalEmail, stored.getEmail());
        assertEquals(originalUsername, stored.getUsername());
    }

    /**
     * B5 / {@code P8-9} — thông tin ngân hàng KHÔNG ghi được qua endpoint này. Trong hệ cũ chỉ có
     * đúng một writer: {@code uploadPaymentQr} ({@code upload-actions.ts:105-106}), nơi người dùng
     * nhập tên ngân hàng và số tài khoản cùng lượt với ảnh QR. Mở một đường JSON ghi được chúng
     * mà không kèm QR là NỚI hành vi — §1.1 cấm cả hai chiều. Hai cột đó đi theo Giai đoạn F.
     */
    @Test
    void updateMyProfile_cannotWriteBankDetails_thoseBelongToTheQrUploadPath() throws Exception {
        User user = newUser("b5_bank");

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentBankName\":\"Vietcombank\","
                                + "\"paymentAccountNum\":\"1234567890\",\"nickname\":\"n\"}"))
                .andExpect(status().isOk());

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertNull(stored.getPaymentBankName());
        assertNull(stored.getPaymentAccountNum());
    }

    @Test
    void updateMyProfile_withoutAuthentication_isRejected() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"an danh\"}"))
                .andExpect(status().isUnauthorized());
    }

    // ─────────────────────────────────────────────────────────── B1 · response nở ra

    @Test
    void getCurrentUser_returnsTheFiveFieldsP8NeedsToRenderTheForm() throws Exception {
        User user = newUser("b1_me");
        user.setNickname("hien thi");
        user.setPhoneNumber("0911111111");
        user.setPaymentBankName("Techcombank");
        user.setPaymentAccountNum("19001234567");
        user.setPaymentQrUrl("https://cdn.example/qr.webp");
        userRepository.save(user);

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("hien thi"))
                .andExpect(jsonPath("$.data.phoneNumber").value("0911111111"))
                .andExpect(jsonPath("$.data.paymentBankName").value("Techcombank"))
                .andExpect(jsonPath("$.data.paymentAccountNum").value("19001234567"))
                .andExpect(jsonPath("$.data.paymentQrUrl").value("https://cdn.example/qr.webp"));
    }

    /**
     * B1 ⚠️ — cảnh báo nguyên văn của checklist: {@code GET /api/v1/users/{username}} dùng
     * {@code UserPublicResponse} RIÊNG, và lượt nở {@code UserResponse} không được kéo theo nó.
     * Đây là chỗ một dòng "tiện tay dùng chung DTO" sẽ rò số tài khoản ngân hàng của mọi người ra
     * một endpoint mà bất kỳ ai đăng nhập cũng gọi được bằng username.
     */
    @Test
    void getUserByUsername_doesNotLeakEmailOrBankDetails() throws Exception {
        User target = newUser("b1_public");
        target.setNickname("hien thi");
        target.setPaymentBankName("Techcombank");
        target.setPaymentAccountNum("19001234567");
        target.setPaymentQrUrl("https://cdn.example/qr.webp");
        target.setPhoneNumber("0911111111");
        userRepository.save(target);

        User viewer = newUser("b1_viewer");
        // OC B2 (Q-OC-2 = c): tra username chỉ trả người CHUNG profile — test này ghim HÌNH DẠNG response, nên hai người
        // phải chung một profile đang hoạt động, nếu không nay là 404.
        shareProfile(ProfileStatus.ACTIVE, target, viewer);

        mockMvc.perform(get("/api/v1/users/" + target.getUsername())
                        .header("Authorization", bearerFor(viewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(target.getUsername()))
                .andExpect(jsonPath("$.data.email").doesNotExist())
                .andExpect(jsonPath("$.data.phoneNumber").doesNotExist())
                .andExpect(jsonPath("$.data.paymentBankName").doesNotExist())
                .andExpect(jsonPath("$.data.paymentAccountNum").doesNotExist())
                .andExpect(jsonPath("$.data.paymentQrUrl").doesNotExist())
                .andExpect(jsonPath("$.data.nickname").doesNotExist());

        assertNotNull(userRepository.findById(target.getId()).orElseThrow().getPaymentAccountNum());
    }
    // ─────────────────────────────── OC B2 (OPEN_ITEMS N47-6, Q-OC-2 = c) · tra username theo profile chung

    private void shareProfile(ProfileStatus status, User... members) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).status(status)
                .deletedAt(status == ProfileStatus.SOFT_DELETED ? java.time.LocalDateTime.now() : null).build());
        for (User m : members) {
            profileAccessRepository.save(ProfileAccess.builder()
                    .userId(m.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        }
    }

    /**
     * Trước bản vá: mọi người đăng nhập tra được bất kỳ username nào của mọi tenant và nhận {@code id} nội bộ. Nay người
     * không chung profile nhận ĐÚNG 404/1001 như username không tồn tại — không thành máy dò tài khoản.
     */
    @Test
    void getUserByUsername_ofSomeoneInNoSharedProfile_isTheSame404AsAnUnknownUsername() throws Exception {
        User stranger = newUser("b2_stranger");
        User viewer = newUser("b2_viewer");
        shareProfile(ProfileStatus.ACTIVE, viewer, newUser("b2_colleague"));
        shareProfile(ProfileStatus.ACTIVE, stranger);

        mockMvc.perform(get("/api/v1/users/" + stranger.getUsername()).header("Authorization", bearerFor(viewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1001))
                .andExpect(jsonPath("$.data").doesNotExist());
        mockMvc.perform(get("/api/v1/users/khong_ton_tai_" + UUID.randomUUID()).header("Authorization", bearerFor(viewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1001));
    }

    /** Chung profile nhưng profile đó đang trong thùng rác ⇒ không còn là "đồng nghiệp" ⇒ 404. */
    @Test
    void getUserByUsername_sharingOnlyATrashedProfile_isNotFound() throws Exception {
        User target = newUser("b2_trash_target");
        User viewer = newUser("b2_trash_viewer");
        shareProfile(ProfileStatus.SOFT_DELETED, target, viewer);

        mockMvc.perform(get("/api/v1/users/" + target.getUsername()).header("Authorization", bearerFor(viewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1001));
    }

    /** Tra chính mình luôn được, kể cả khi chưa thuộc profile nào (tài khoản mới). */
    @Test
    void getUserByUsername_ofYourself_worksEvenWithoutAnyProfile() throws Exception {
        User me = newUser("b2_self");

        mockMvc.perform(get("/api/v1/users/" + me.getUsername()).header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(me.getId()));
    }

    /** Trần 30 lượt/phút theo NGƯỜI GỌI — chặn quét hàng loạt kể cả trong phạm vi đồng nghiệp. */
    @Test
    void getUserByUsername_isRateLimitedPerCaller() throws Exception {
        User viewer = newUser("b2_rl_viewer");
        User colleague = newUser("b2_rl_colleague");
        shareProfile(ProfileStatus.ACTIVE, viewer, colleague);

        for (int i = 0; i < 30; i++) {
            mockMvc.perform(get("/api/v1/users/" + colleague.getUsername()).header("Authorization", bearerFor(viewer)))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/users/" + colleague.getUsername()).header("Authorization", bearerFor(viewer)))
                .andExpect(status().isTooManyRequests());
    }

    // ─────────────────────────────────────────────────────────── V103 · time zone

    /**
     * V103 (deadline time zones): the web sends the browser's zone alone — it is stored, read back by GET /me, and the
     * nickname / phone number are NOT cleared by a body that does not name them (unlike the legacy overwrite above).
     */
    @Test
    void updateMyProfile_timeZoneAlone_setsItAndKeepsTheProfile() throws Exception {
        User user = newUser("tz_set");
        user.setNickname("Phuoc");
        user.setPhoneNumber("0900000000");
        userRepository.save(user);

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"timeZone\":\"Europe/London\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeZone").value("Europe/London"))
                .andExpect(jsonPath("$.data.nickname").value("Phuoc"));
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeZone").value("Europe/London"));

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertEquals("Europe/London", stored.getTimeZone());
        assertEquals("Phuoc", stored.getNickname());
        assertEquals("0900000000", stored.getPhoneNumber());

        // A profile save without timeZone keeps the zone; "" clears it.
        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"P\",\"phoneNumber\":\"1\"}"))
                .andExpect(status().isOk());
        assertEquals("Europe/London", userRepository.findById(user.getId()).orElseThrow().getTimeZone());
        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"timeZone\":\"\"}"))
                .andExpect(status().isOk());
        assertNull(userRepository.findById(user.getId()).orElseThrow().getTimeZone());
    }

    @Test
    void updateMyProfile_unknownTimeZone_is400AndWritesNothing() throws Exception {
        User user = newUser("tz_bad");
        for (String bad : new String[]{"Mars/Olympus", "+07:00", "GMT+7"}) {
            mockMvc.perform(patch("/api/v1/users/me")
                            .with(csrf()).header("Authorization", bearerFor(user))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"timeZone\":\"" + bad + "\"}"))
                    .andExpect(status().isBadRequest());
        }
        assertNull(userRepository.findById(user.getId()).orElseThrow().getTimeZone());
    }
}
