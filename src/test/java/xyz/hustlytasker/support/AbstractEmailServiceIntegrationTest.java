package xyz.hustlytasker.support;

import org.springframework.test.context.bean.override.mockito.MockitoBean;
import xyz.hustlytasker.auth.service.EmailService;

/**
 * N68 (D-CI-2) — nhóm test mock {@link EmailService}. Khai mock ở MỘT chỗ để mọi lớp trong nhóm dùng chung một context.
 */
public abstract class AbstractEmailServiceIntegrationTest extends AbstractIntegrationTest {

    @MockitoBean
    protected EmailService emailService;
}
