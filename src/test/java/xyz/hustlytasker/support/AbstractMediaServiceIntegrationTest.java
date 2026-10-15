package xyz.hustlytasker.support;

import org.springframework.test.context.bean.override.mockito.MockitoBean;
import xyz.hustlytasker.media.service.MediaService;

/**
 * N68 (D-CI-2) — nhóm test mock {@link MediaService}. Khai mock ở MỘT chỗ để mọi lớp trong nhóm dùng chung một context.
 */
public abstract class AbstractMediaServiceIntegrationTest extends AbstractIntegrationTest {

    @MockitoBean
    protected MediaService mediaService;
}
