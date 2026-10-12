package xyz.hustlytasker.support;

import org.springframework.test.context.bean.override.mockito.MockitoBean;
import xyz.hustlytasker.portal.audit.AuditLogService;

/**
 * N68 (D-CI-2) — nhóm test mock {@link AuditLogService}. Khai mock ở MỘT chỗ để mọi lớp trong nhóm dùng chung một context.
 */
public abstract class AbstractAuditLogServiceIntegrationTest extends AbstractIntegrationTest {

    @MockitoBean
    protected AuditLogService auditLogService;
}
