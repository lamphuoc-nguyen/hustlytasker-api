package xyz.hustlytasker.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * N68 (D-CI-2) — lớp cha của mọi test tích hợp Spring. Mọi lớp con có CÙNG cấu hình context (cùng container, cùng một
 * {@code @DynamicPropertySource}, cùng tập mock) ⇒ Spring dựng context MỘT lần và dùng lại cho cả nhóm.
 *
 * <p><b>Lớp con không được</b> khai thêm {@code @MockitoBean}/{@code @MockitoSpyBean}, {@code @TestPropertySource},
 * {@code properties =}, {@code @DirtiesContext} hay {@code @DynamicPropertySource}: mỗi thứ đó đẻ thêm một context. Cần
 * mock riêng thì dùng lớp cha trung gian cho cả nhóm (vd. {@link AbstractClockIntegrationTest}) để khoá cache trùng nhau.
 *
 * <p>DB dùng chung giữa các lớp và KHÔNG được dọn (migration có seed data): test phải tự sinh dữ liệu duy nhất và đếm
 * theo dữ liệu của mình (hoặc chênh lệch trước/sau), không đếm cả bảng. Redis được {@code FLUSHALL} sau mỗi lớp
 * ({@link SharedStateCleanupListener}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = SharedStateCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public abstract class AbstractIntegrationTest {

    /** Hầu hết test tích hợp đã mock mail; để ở đây cho MỌI lớp con có cùng tập mock. */
    @MockitoBean
    protected JavaMailSender javaMailSender;

    @DynamicPropertySource
    static void sharedContainerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", SharedContainers::jdbcUrl);
        registry.add("spring.datasource.username", SharedContainers::username);
        registry.add("spring.datasource.password", SharedContainers::password);
        registry.add("spring.data.redis.host", SharedContainers::redisHost);
        registry.add("spring.data.redis.port", SharedContainers::redisPort);
    }
}
