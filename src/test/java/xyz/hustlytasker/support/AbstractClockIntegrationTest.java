package xyz.hustlytasker.support;

import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;

/**
 * N68 (D-CI-2) — nhóm test đóng băng bean {@link Clock}. Khai mock ở MỘT chỗ để mọi lớp trong nhóm dùng chung một context
 * (khoá cache không phụ thuộc tên field hay cách khai ở từng lớp con).
 *
 * <p>Lưu ý DB chung: dữ liệu ghi dưới đồng hồ giả (quá khứ/tương lai) nằm lại cho các lớp sau — test janitor phải lọc
 * theo dữ liệu của chính mình, không quét/đếm cả bảng.
 */
public abstract class AbstractClockIntegrationTest extends AbstractIntegrationTest {

    @MockitoBean
    protected Clock clock;
}
