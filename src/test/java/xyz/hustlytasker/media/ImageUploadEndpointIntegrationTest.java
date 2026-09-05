package xyz.hustlytasker.media;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P8 Giai đoạn F — bốn endpoint upload ở tầng HTTP: guard, IDOR, wiring, và {@code P8-9}.
 *
 * <h2>{@code MediaService} bị mock CÓ CHỦ ĐÍCH</h2>
 * Xử lý ảnh thật cần ImageMagick, thứ chỉ tồn tại trong image Docker. Mock nó ở đây tách được hai
 * câu hỏi độc lập: <i>"guard có đúng không"</i> (file này) và <i>"ảnh có ra đúng 512×512 webp
 * không"</i> ({@code ImageMagickMediaServiceTest} cho tham số, {@code ImageMagickLiveTest} cho
 * pipeline thật). Trộn hai câu hỏi lại sẽ làm cả hai không kiểm được ở đây.
 *
 * <p>⚠️ Và nó cho phép kiểm một điều mà pipeline thật che mất: <b>guard phải chặn TRƯỚC khi tốn một
 * giây CPU nào cho việc xử lý ảnh</b>. {@code verify(mediaService, never())} là cách duy nhất chứng
 * minh điều đó.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ImageUploadEndpointIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private MediaService mediaService;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;

    @BeforeEach
    void stubMedia() {
        org.mockito.Mockito.doReturn("https://cdn.example/processed.webp")
                .when(mediaService).storeImage(any(), any(), any());
    }

    private User newUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Profile newProfile(User owner, ProfileRole role) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(owner.getId()).profileId(profile.getId()).role(role).build());
        return profile;
    }

    private MockMultipartFile png(String field) {
        return new MockMultipartFile(field, "x.png", "image/png", new byte[]{1, 2, 3, 4});
    }

    // ───────────────────────────────────────────── avatar

    @Test
    void uploadAvatar_storesUrlOnTheCallersOwnRow() throws Exception {
        User user = newUser("f_avatar");

        mockMvc.perform(multipart("/api/v1/users/me/avatar").file(png("file"))
                        .with(csrf()).header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").value("https://cdn.example/processed.webp"));

        assertEquals("https://cdn.example/processed.webp",
                userRepository.findById(user.getId()).orElseThrow().getAvatarUrl());
        verify(mediaService).storeImage(eq(ImageVariant.AVATAR), eq(user.getId()), any());
    }

    /**
     * D3 — không có tham số nào để trỏ sang người khác. Hệ cũ từng nhận {@code userId} ở đúng đây và
     * phải vá ("AUDIT R1 — BLOCKER", {@code upload-actions.ts:122-125}).
     */
    @Test
    void uploadAvatar_cannotTargetAnotherUser_evenWithUserIdInTheForm() throws Exception {
        User attacker = newUser("f_atk");
        User victim = newUser("f_vic");

        mockMvc.perform(multipart("/api/v1/users/me/avatar").file(png("file"))
                        .param("userId", victim.getId())
                        .with(csrf()).header("Authorization", bearerFor(attacker)))
                .andExpect(status().isOk());

        assertNull(userRepository.findById(victim.getId()).orElseThrow().getAvatarUrl(),
                "nan nhan KHONG duoc bi doi avatar");
        assertEquals("https://cdn.example/processed.webp",
                userRepository.findById(attacker.getId()).orElseThrow().getAvatarUrl());
    }

    @Test
    void uploadAvatar_withoutAuthentication_isRejected_andNeverTouchesImagePipeline() throws Exception {
        mockMvc.perform(multipart("/api/v1/users/me/avatar").file(png("file")).with(csrf()))
                .andExpect(status().isUnauthorized());
        verify(mediaService, never()).storeImage(any(), any(), any());
    }

    // ───────────────────────────────────────────── payment QR (P8-9)

    /**
     * {@code P8-9} — ba cột ghi CÙNG một lượt. Đây là điều Giai đoạn B cố ý không làm, và test này
     * là chỗ nó thật sự được thực hiện.
     */
    @Test
    void uploadPaymentQr_writesQrUrlAndBankDetailsTogether() throws Exception {
        User user = newUser("f_qr");

        mockMvc.perform(multipart("/api/v1/users/me/payment-qr").file(png("file"))
                        .param("bankName", "Vietcombank")
                        .param("accountNum", "1234567890")
                        .with(csrf()).header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentQrUrl").value("https://cdn.example/processed.webp"))
                .andExpect(jsonPath("$.data.paymentBankName").value("Vietcombank"))
                .andExpect(jsonPath("$.data.paymentAccountNum").value("1234567890"));

        User stored = userRepository.findById(user.getId()).orElseThrow();
        assertEquals("Vietcombank", stored.getPaymentBankName());
        assertEquals("1234567890", stored.getPaymentAccountNum());
        verify(mediaService).storeImage(eq(ImageVariant.PAYMENT_QR), eq(user.getId()), any());
    }

    // ───────────────────────────────────────────── banner / logo (F2 · OWNER)

    @Test
    void uploadProfileBanner_asOwner_succeeds_andUsesTheRectangularVariant() throws Exception {
        User owner = newUser("f_banner");
        Profile profile = newProfile(owner, ProfileRole.OWNER);

        mockMvc.perform(multipart("/api/v1/profiles/" + profile.getId() + "/banner").file(png("file"))
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertEquals("https://cdn.example/processed.webp",
                profileRepository.findById(profile.getId()).orElseThrow().getBannerUrl());
        verify(mediaService).storeImage(eq(ImageVariant.PROFILE_BANNER), eq(profile.getId()), any());
    }

    @Test
    void uploadProfileLogo_asOwner_succeeds() throws Exception {
        User owner = newUser("f_logo");
        Profile profile = newProfile(owner, ProfileRole.OWNER);

        mockMvc.perform(multipart("/api/v1/profiles/" + profile.getId() + "/logo").file(png("file"))
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertEquals("https://cdn.example/processed.webp",
                profileRepository.findById(profile.getId()).orElseThrow().getLogoUrl());
        verify(mediaService).storeImage(eq(ImageVariant.PROFILE_LOGO), eq(profile.getId()), any());
    }

    /** F2 — banner/logo là OWNER, không phải "thành viên bất kỳ". */
    @Test
    void uploadProfileImages_asNonOwnerMember_areForbidden_andNeverReachTheImagePipeline() throws Exception {
        User owner = newUser("f_guard_owner");
        User member = newUser("f_guard_member");
        Profile profile = newProfile(owner, ProfileRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(multipart("/api/v1/profiles/" + profile.getId() + "/banner").file(png("file"))
                        .with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart("/api/v1/profiles/" + profile.getId() + "/logo").file(png("file"))
                        .with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden());

        // Guard phải chặn TRƯỚC khi tốn CPU xử lý ảnh — không chỉ trước khi ghi DB.
        verify(mediaService, never()).storeImage(any(), any(), any());
        assertNull(profileRepository.findById(profile.getId()).orElseThrow().getBannerUrl());
    }

    @Test
    void uploadProfileImages_asOutsider_areForbidden() throws Exception {
        User owner = newUser("f_out_owner");
        User outsider = newUser("f_out_other");
        Profile profile = newProfile(owner, ProfileRole.OWNER);

        mockMvc.perform(multipart("/api/v1/profiles/" + profile.getId() + "/banner").file(png("file"))
                        .with(csrf()).header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden());
        verify(mediaService, never()).storeImage(any(), any(), any());
    }
}
