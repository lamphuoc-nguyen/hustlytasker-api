package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;

/**
 * Chỉ làm đúng một việc: INSERT một {@link ReviewFolder} trong MỘT TRANSACTION RIÊNG.
 *
 * <p><b>Vì sao phải là một bean riêng, không phải một method private của
 * {@link ReviewFolderPathResolver}:</b> {@code @Transactional} chỉ có hiệu lực khi lời gọi đi qua
 * proxy của Spring. Gọi từ method này sang method khác trong CÙNG một class là self-invocation — proxy
 * bị bỏ qua hoàn toàn và {@code REQUIRES_NEW} im lặng không xảy ra. Đó là lỗi không có triệu chứng cho
 * tới khi hai người dùng đua nhau.
 *
 * <p><b>Vì sao phải REQUIRES_NEW:</b> insert này có thể va unique index
 * ({@code ReviewFolder_systemKey_key} hoặc {@code review_folder_name_per_parent}) khi hai request cùng
 * tạo một folder. Trong Postgres, một câu lệnh lỗi làm HỎNG CẢ TRANSACTION — mọi câu sau đó trả
 * "current transaction is aborted". Nghĩa là bắt exception rồi đọc lại NGAY TRONG transaction đó là
 * vô nghĩa: câu đọc lại cũng chết. Tách ra transaction con thì đổ vỡ chỉ giới hạn trong đó, còn
 * transaction cha (dùng connection khác) vẫn khoẻ để đọc lại row mà người thắng vừa commit.
 *
 * <p>Đánh đổi đã biết: nếu transaction cha lỗi về sau, folder do transaction con tạo vẫn còn lại. Đó
 * là một folder rỗng, không rò rỉ gì và lần upload sau dùng lại được — rẻ hơn nhiều so với việc mất
 * khả năng phục hồi sau va chạm.
 */
@Component
@RequiredArgsConstructor
public class ReviewFolderWriter {

    private final ReviewFolderRepository folderRepository;

    /**
     * @throws org.springframework.dao.DataIntegrityViolationException khi người khác vừa tạo trước —
     *         caller phải bắt và đọc lại, xem {@link ReviewFolderPathResolver}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReviewFolder insert(ReviewFolder folder) {
        // saveAndFlush chứ không save: cần constraint violation nổ ngay tại đây để transaction con
        // kết thúc gọn, thay vì nổ lúc commit khi caller đã đi tiếp. Cùng khuôn F02
        // (ProfileServiceImpl.createWorkspace / WorkspaceServiceImpl.rollover).
        return folderRepository.saveAndFlush(folder);
    }
}
