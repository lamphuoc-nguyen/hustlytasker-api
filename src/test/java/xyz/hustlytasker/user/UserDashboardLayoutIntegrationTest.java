package xyz.hustlytasker.user;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserDashboardLayout;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserDashboardLayoutRepository;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Bố cục panel widget trang Dashboard, lưu theo tài khoản — {@code /api/v1/users/me/dashboard-layout}. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class UserDashboardLayoutIntegrationTest {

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

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private UserDashboardLayoutRepository layoutRepository;

    private static final String PATH = "/api/v1/users/me/dashboard-layout";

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

    private void save(User user, String json) throws Exception {
        mockMvc.perform(put(PATH)
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk());
    }

    @Test
    void neverSaved_returnsNullWidgets_notA404() throws Exception {
        User user = newUser("layout_empty");

        mockMvc.perform(get(PATH).header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.widgets").doesNotExist())
                .andExpect(jsonPath("$.data.sizePresets").isMap());
    }

    @Test
    void savedOrderAndSizes_areReadBack_andASecondSaveOverwrites() throws Exception {
        User user = newUser("layout_save");

        save(user, "{\"widgets\":[\"clients\",\"salary\",\"members\"],"
                + "\"sizePresets\":{\"salary\":\"expanded\",\"members\":\"compact\"}}");

        mockMvc.perform(get(PATH).header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.widgets[0]").value("clients"))
                .andExpect(jsonPath("$.data.widgets[1]").value("salary"))
                .andExpect(jsonPath("$.data.widgets[2]").value("members"))
                .andExpect(jsonPath("$.data.sizePresets.salary").value("expanded"))
                .andExpect(jsonPath("$.data.sizePresets.members").value("compact"));

        // Lượt kéo tiếp theo — ghi đè toàn bộ, không merge: "members" đã tắt và mất cỡ cũ của nó.
        save(user, "{\"widgets\":[\"salary\",\"clients\"],\"sizePresets\":{\"salary\":\"expanded\"}}");

        UserDashboardLayout stored = layoutRepository.findById(user.getId()).orElseThrow();
        assertEquals(List.of("salary", "clients"), stored.getWidgets());
        assertEquals(Map.of("salary", "expanded"), stored.getSizePresets());
    }

    @Test
    void emptyWidgetList_isStoredAsEmpty_notAsNeverSaved() throws Exception {
        User user = newUser("layout_all_off");

        save(user, "{\"widgets\":[]}");

        mockMvc.perform(get(PATH).header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.widgets").isArray())
                .andExpect(jsonPath("$.data.widgets.length()").value(0));
    }

    @Test
    void duplicatesAreCollapsed_andComfortableIsNotStored() throws Exception {
        User user = newUser("layout_normalize");

        save(user, "{\"widgets\":[\"salary\",\"clients\",\"salary\"],"
                + "\"sizePresets\":{\"salary\":\"comfortable\",\"clients\":\"compact\"}}");

        UserDashboardLayout stored = layoutRepository.findById(user.getId()).orElseThrow();
        assertEquals(List.of("salary", "clients"), stored.getWidgets());
        assertEquals(Map.of("clients", "compact"), stored.getSizePresets());
    }

    @Test
    void layoutsBelongToTheCaller_oneUsersSaveNeverShowsUpForAnother() throws Exception {
        User first = newUser("layout_a");
        User second = newUser("layout_b");

        save(first, "{\"widgets\":[\"clients\"]}");

        mockMvc.perform(get(PATH).header("Authorization", bearerFor(second)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.widgets").doesNotExist());

        // Thân request không có trường định danh nào — gửi id người khác vẫn rơi vào chính người gọi.
        save(second, "{\"userId\":\"" + first.getId() + "\",\"widgets\":[\"salary\"]}");
        assertEquals(List.of("clients"), layoutRepository.findById(first.getId()).orElseThrow().getWidgets());
        assertEquals(List.of("salary"), layoutRepository.findById(second.getId()).orElseThrow().getWidgets());
    }

    @Test
    void invalidBodies_areRejected_andNothingIsStored() throws Exception {
        User user = newUser("layout_invalid");

        for (String body : List.of(
                "{}",
                "{\"widgets\":[\"has space\"]}",
                "{\"widgets\":[\"salary\"],\"sizePresets\":{\"salary\":\"huge\"}}",
                "{\"widgets\":[" + "\"w\",".repeat(51) + "\"w\"]}")) {
            mockMvc.perform(put(PATH)
                            .with(csrf()).header("Authorization", bearerFor(user))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }

        assertTrue(layoutRepository.findById(user.getId()).isEmpty());
    }

    @Test
    void withoutAuthentication_isRejected() throws Exception {
        mockMvc.perform(put(PATH)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"widgets\":[\"salary\"]}"))
                .andExpect(status().isUnauthorized());
    }
}
