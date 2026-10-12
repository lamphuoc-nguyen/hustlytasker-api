package xyz.hustlytasker.support;

import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import xyz.hustlytasker.auth.service.EmailService;

/**
 * N68 (D-CI-2) — nhóm test theo dõi {@link EmailService} THẬT (bản mock-mode của profile local) bằng spy: kiểm nội dung thư
 * mời / thư gửi khách mà vẫn chạy đúng code dựng thư. Khác {@link AbstractEmailServiceIntegrationTest} (thay hẳn bằng mock),
 * nên là một context riêng — khai ở MỘT chỗ để cả nhóm dùng chung context đó.
 */
public abstract class AbstractEmailServiceSpyIntegrationTest extends AbstractIntegrationTest {

    @MockitoSpyBean
    protected EmailService emailService;
}
