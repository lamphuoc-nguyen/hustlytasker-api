package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Dựng cây {@code ReviewFolder} (quyết định A13 — trả lời R4 của checklist).
 *
 * <p>Diagram F06 chỉ nhắc TÊN {@code ensureRootFolder}/{@code ensureTaskFolderPath} chứ không mô tả
 * luật dựng cây, nên quy ước dưới đây là quyết định của dự án, không phải bản dịch từ diagram:
 * <pre>
 *   root của workspace : parentId=null, path="/",               depth=0, systemKey="ws:{workspaceId}:root"
 *   folder của task    : parentId=root, path="/Tasks/{taskId}", depth=1, taskId set, systemKey=null
 *   upload không có task: nằm thẳng ở root
 * </pre>
 *
 * <p><b>systemKey BẮT BUỘC nhúng workspaceId:</b> {@code ReviewFolder_systemKey_key} là UNIQUE TOÀN
 * CỤC (V1:3154), không phải unique theo workspace. Đặt {@code systemKey="root"} sẽ chạy đẹp cho
 * workspace đầu tiên rồi vỡ ở workspace thứ hai — bằng constraint violation lúc runtime, không phải
 * lúc review code.
 *
 * <p>Mọi insert đi qua {@link ReviewFolderWriter} (transaction riêng) — đọc javadoc của class đó để
 * biết vì sao không được inline nó vào đây.
 */
@Component
@RequiredArgsConstructor
public class ReviewFolderPathResolver {

    public static final String ROOT_FOLDER_NAME = "Review";
    public static final String ROOT_PATH = "/";
    public static final String TASKS_SEGMENT = "Tasks";

    private final ReviewFolderRepository folderRepository;
    private final ReviewFolderWriter folderWriter;

    public static String rootSystemKey(String workspaceId) {
        return "ws:" + workspaceId + ":root";
    }

    public static String taskFolderPath(String taskId) {
        return ROOT_PATH + TASKS_SEGMENT + "/" + taskId;
    }

    public ReviewFolder ensureRootFolder(String workspaceId, String createdById) {
        String systemKey = rootSystemKey(workspaceId);
        return findOrCreate(
                () -> folderRepository.findBySystemKey(systemKey),
                () -> ReviewFolder.builder()
                        .workspaceId(workspaceId)
                        .parentId(null)
                        .name(ROOT_FOLDER_NAME)
                        .path(ROOT_PATH)
                        .depth(0)
                        .systemKey(systemKey)
                        .createdById(createdById)
                        .build());
    }

    /**
     * @param taskId dùng luôn làm TÊN folder khi TẠO, không phải tiêu đề task: tiêu đề đổi được và trùng
     *               được, trong khi unique index nằm trên {@code (parentId, lower(name))}.
     *
     * <p><b>Tra theo cột {@code taskId}, không theo tên dưới root</b> (RV G, quy ước 4): từ Giai đoạn G người dùng đổi tên
     * và di chuyển được thư mục task. Tra theo tên sẽ không thấy nó nữa và lặng lẽ đẻ thư mục task thứ hai ở root ở lần
     * upload kế tiếp — asset của cùng một task tách làm hai chỗ.
     *
     * <p><b>RV-29 — tên bị chiếm:</b> tra theo cột nhưng tạo theo tên, nên một thư mục SỐNG ở root mang đúng tên taskId mà
     * không gắn task (người dùng tự đặt, hoặc bản copy của thư mục task — copy không mang {@code taskId}) làm lượt tạo va
     * {@code review_folder_name_per_parent}, lượt tra lại theo taskId vẫn trượt ⇒ mọi upload của task chết ở 400 chung. Tên
     * chỉ để hiển thị ⇒ thử " (2)", " (3)"… (khuôn Q-RV-13 của Explorer). Mỗi lượt thử đi lại {@link #findOrCreate} nên vẫn
     * tra theo taskId trước — người thắng đua ở lượt trước được dùng lại, không đẻ thư mục thứ hai. Vi phạm ràng buộc KHÁC
     * thì ném ngay như cũ. Không khoá cây: đường upload không cầm khoá đó, index là người phân xử.
     */
    public ReviewFolder ensureTaskFolder(ReviewFolder root, String taskId, String createdById) {
        Supplier<Optional<ReviewFolder>> finder = () -> folderRepository
                .findFirstByWorkspaceIdAndTaskIdAndDeletedAtIsNullOrderByCreatedAtAsc(root.getWorkspaceId(), taskId);
        DataIntegrityViolationException firstNameClash = null;
        for (int attempt = 1; attempt <= MAX_TASK_FOLDER_NAME_ATTEMPTS; attempt++) {
            String name = attempt == 1 ? taskId : taskId + " (" + attempt + ")";
            try {
                return findOrCreate(finder, () -> ReviewFolder.builder()
                        .workspaceId(root.getWorkspaceId())
                        .parentId(root.getId())
                        .name(name)
                        .path(taskFolderPath(taskId))
                        .depth(1)
                        .taskId(taskId)
                        .createdById(createdById)
                        .build());
            } catch (DataIntegrityViolationException e) {
                if (!isFolderNameClash(e)) {
                    throw e;
                }
                if (firstNameClash == null) {
                    firstNameClash = e;
                }
            }
        }
        throw firstNameClash;
    }

    /**
     * Velox project page — the "Raw files & assets" folder of a project (a client or sub-client, decision A). Same shape as
     * {@link #ensureTaskFolder}: looked up by the {@code clientId} column, never by name (it can be renamed or moved), created
     * under the workspace root named after the project, with " (n)" when a sibling already has that name. A concurrent first
     * open resolves the same way as tasks: both try the same name, the loser's clash sends it back to the lookup, which now
     * sees the winner.
     *
     * <p>{@code clientId} is a client id as text ({@code ReviewFolder.clientId} is a text column). {@code review} can't read
     * the client module, so the caller vouches for it — it only ever names a folder inside the caller's own workspace.
     */
    public ReviewFolder ensureProjectFolder(ReviewFolder root, String clientId, String name, String createdById) {
        Supplier<Optional<ReviewFolder>> finder = () -> folderRepository
                .findFirstByWorkspaceIdAndClientIdAndDeletedAtIsNullOrderByCreatedAtAsc(root.getWorkspaceId(), clientId);
        DataIntegrityViolationException firstNameClash = null;
        for (int attempt = 1; attempt <= MAX_TASK_FOLDER_NAME_ATTEMPTS; attempt++) {
            String folderName = attempt == 1 ? name : name + " (" + attempt + ")";
            try {
                return findOrCreate(finder, () -> ReviewFolder.builder()
                        .workspaceId(root.getWorkspaceId())
                        .parentId(root.getId())
                        .name(folderName)
                        .path(ROOT_PATH + folderName)
                        .depth(1)
                        .clientId(clientId)
                        .createdById(createdById)
                        .build());
            } catch (DataIntegrityViolationException e) {
                if (!isFolderNameClash(e)) {
                    throw e;
                }
                if (firstNameClash == null) {
                    firstNameClash = e;
                }
            }
        }
        throw firstNameClash;
    }

    /** RV-29: trần số tên thử cho thư mục task — mỗi lượt là một transaction con, và hơn vài thư mục chiếm tên là dữ liệu lạ. */
    static final int MAX_TASK_FOLDER_NAME_ATTEMPTS = 20;

    private static boolean isFolderNameClash(DataIntegrityViolationException e) {
        String message = e.getMostSpecificCause().getMessage();
        return message != null && message.contains("review_folder_name_per_parent");
    }

    /**
     * Tra trước, không có thì tạo; thua cuộc đua thì tra lại.
     *
     * <p>Lần tra lại nằm ở transaction NGOÀI (transaction con đã rollback và biến mất cùng lỗi), nên
     * nó đọc được row mà người thắng vừa commit. Nếu vẫn không thấy thì ném lại đúng exception gốc —
     * lúc đó vấn đề không còn là đua nhau nữa mà là một constraint khác, và nuốt nó đi sẽ chỉ làm
     * nguyên nhân thật biến mất.
     */
    private ReviewFolder findOrCreate(Supplier<Optional<ReviewFolder>> finder, Supplier<ReviewFolder> factory) {
        Optional<ReviewFolder> existing = finder.get();
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return folderWriter.insert(factory.get());
        } catch (DataIntegrityViolationException e) {
            return finder.get().orElseThrow(() -> e);
        }
    }
}
