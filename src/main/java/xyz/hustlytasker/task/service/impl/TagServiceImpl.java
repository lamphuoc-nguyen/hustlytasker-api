package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.CreateTagRequest;
import xyz.hustlytasker.task.dto.request.SetTaskTagsRequest;
import xyz.hustlytasker.task.dto.request.UpdateTagRequest;
import xyz.hustlytasker.task.dto.response.TagCategoryResponse;
import xyz.hustlytasker.task.entity.TagCategory;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskTag;
import xyz.hustlytasker.task.repository.TagCategoryRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskTagRepository;
import xyz.hustlytasker.task.service.TagService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * P8 Giai đoạn E. Bảng guard đầy đủ ở javadoc {@link TagService} — đọc nó trước khi sửa file này.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TagServiceImpl implements TagService {

    /** E7 / D5 — trần của hệ cũ ({@code MAX_TAGS_PER_USER}, {@code tag-actions.ts:9}). */
    private static final int MAX_TAGS_PER_USER = 15;

    /** Trần độ dài tên tag ở đường TẠO ({@code tag-actions.ts:71}). Đường SỬA cố ý không có — xem `P8-17`. */
    private static final int MAX_TAG_NAME_LENGTH = 30;

    private final TagCategoryRepository tagCategoryRepository;
    private final TaskTagRepository taskTagRepository;
    private final TaskRepository taskRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final EntitlementsService entitlementsService;
    // Start gate (V107): the task's content stays closed to its assigned editor until Start, while the workspace requires it.
    private final xyz.hustlytasker.task.util.StartGate startGate;
    private final xyz.hustlytasker.task.util.TaskAccessGuard taskAccessGuard;

    @Override
    public List<TagCategoryResponse> getTagsForUser(String userId, String workspaceId) {
        // MEMBER, không phải ADMIN — xem bảng guard ở TagService (`P8-14`).
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);

        String profileId = resolveProfileId(workspaceId);
        return tagCategoryRepository
                .findByUserIdAndProfileIdAndWorkspaceIdOrderByCreatedAtAsc(userId, profileId, workspaceId)
                .stream()
                .map(TagCategoryResponse::fromEntity)
                .toList();
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Thứ tự guard giữ nguyên hệ cũ: trần 15 TRƯỚC, trùng tên SAU</h2>
     * ({@code tag-actions.ts:73-83}.) Người đã đủ 15 tag mà tạo thêm một tag trùng tên sẽ nhận
     * <i>"Đã đạt giới hạn 15 tags"</i>, không phải <i>"Tag đã tồn tại"</i>. Đảo thứ tự là đổi thông
     * điệp người dùng đọc trong một trường hợp có thật.
     */
    @Override
    @Transactional
    public TagCategoryResponse createTag(String userId, String workspaceId, CreateTagRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        assertWriteAllowedFor(workspaceId);

        String profileId = resolveProfileId(workspaceId);
        String trimmed = trimOrThrow(request.getName());
        if (trimmed.length() > MAX_TAG_NAME_LENGTH) {
            throw new AppException(ErrorCode.TAG_NAME_TOO_LONG);
        }

        // D5 — đếm theo userId TRÊN TOÀN TÀI KHOẢN, không theo workspace. Xem javadoc repository.
        if (tagCategoryRepository.countByUserId(userId) >= MAX_TAGS_PER_USER) {
            throw new AppException(ErrorCode.TAG_LIMIT_REACHED);
        }
        if (tagCategoryRepository.findByUserIdAndNameIgnoreCase(userId, trimmed).isPresent()) {
            throw new AppException(ErrorCode.TAG_ALREADY_EXISTS);
        }

        TagCategory tag = tagCategoryRepository.save(TagCategory.builder()
                .name(trimmed)
                .profileId(profileId)
                .userId(userId)
                .workspaceId(workspaceId)
                .build());
        return TagCategoryResponse.fromEntity(tag);
    }

    @Override
    @Transactional
    public TagCategoryResponse updateTag(String userId, String workspaceId, String tagId,
                                         UpdateTagRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        assertWriteAllowedFor(workspaceId);

        // ⚠️ Hệ cũ chỉ kiểm RỖNG ở đường sửa — không trần 30 ký tự, không guard trùng tên
        // (`tag-actions.ts:100-102`). Bất đối xứng đó được giữ nguyên có chủ đích; thêm hai guard
        // kia vào đây là SIẾT hành vi (§1.1). Xem `P8-17`.
        String trimmed = trimOrThrow(request.getName());

        TagCategory tag = loadOwnedTag(userId, workspaceId, tagId);
        tag.setName(trimmed);
        return TagCategoryResponse.fromEntity(tagCategoryRepository.save(tag));
    }

    @Override
    @Transactional
    public void deleteTag(String userId, String workspaceId, String tagId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        assertWriteAllowedFor(workspaceId);

        TagCategory tag = loadOwnedTag(userId, workspaceId, tagId);
        // KHÔNG xoá tay TaskTag: FK `TaskTag_tagCategoryId_fkey` là ON DELETE CASCADE
        // (`V1__baseline.sql:4558`). Đã kiểm schema, không suy đoán — bài học `P6-2`: cùng chữ
        // "cascade" trên diagram có thể là SET NULL, RESTRICT hoặc CASCADE tuỳ FK, và ba kết cục đó
        // khác hẳn nhau. Có test ghim rằng TaskTag biến mất theo.
        tagCategoryRepository.delete(tag);
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Trục tenant được kẹp ở ĐÂU (E3)</h2>
     * {@code TaskTag} không có {@code workspaceId}, nên hai bước dưới đây là toàn bộ lớp bảo vệ —
     * {@code WorkspaceScopedRepositoryTest} không soi {@code TaskTagRepository}:
     * <ol>
     *   <li><b>Workspace</b> đọc RA TỪ hàng {@code Task}, rồi mới {@code verifyAccess(ADMIN)}. Không
     *       tin {@code workspaceId} nào từ client — đây là pattern {@code loadTaskForCaller} của F04.</li>
     *   <li><b>Quyền sở hữu tag</b>: mọi id trong danh sách phải là tag của CHÍNH người gọi
     *       ({@code tag-actions.ts:159-164}) <b>và thuộc workspace của task</b>. Vế đầu chặn "gán tag của
     *       người khác vào task của mình"; vế sau thêm ở OC A5 (OPEN_ITEMS N47-8) — {@code userId} một mình
     *       KHÔNG chặn được tag của chính người gọi ở workspace khác (cùng người là ADMIN hai workspace).</li>
     * </ol>
     *
     * <h2>⚠️ Khử trùng lặp danh sách trước khi ghi</h2>
     * Có UNIQUE index trên {@code (taskId, tagCategoryId)} ({@code V1:3441}). Client gửi cùng một id
     * hai lần sẽ làm cả lượt ghi ném lỗi ràng buộc — một lỗi 500 cho một thao tác hợp lý. Hệ cũ dùng
     * {@code createMany} của Prisma và cũng vỡ y hệt, nên khử trùng lặp ở đây là <b>sửa một lỗi</b>,
     * không phải đổi hành vi: kết quả quan sát được (task có đúng tập tag đó) không đổi.
     *
     * <h2>So sánh ĐỘ DÀI sau khi khử trùng lặp, không trước</h2>
     * {@code findByIdInAndUserIdAndWorkspaceId} trả về tag phân biệt; nếu so với độ dài danh sách gốc (có trùng)
     * thì một request hợp lệ gửi id lặp sẽ bị từ chối nhầm là "tag không thuộc về bạn".
     */
    @Override
    @Transactional
    public List<TagCategoryResponse> setTaskTags(String userId, String taskId, SetTaskTagsRequest request) {
        Task task = loadTaskWithAccess(userId, taskId, WorkspaceRole.ADMIN);
        assertWriteAllowedFor(task.getWorkspaceId());

        List<String> requestedIds = request.getTagCategoryIds() == null
                ? List.of()
                : new ArrayList<>(new LinkedHashSet<>(request.getTagCategoryIds()));

        List<TagCategory> owned = List.of();
        if (!requestedIds.isEmpty()) {
            owned = tagCategoryRepository.findByIdInAndUserIdAndWorkspaceId(requestedIds, userId, task.getWorkspaceId());
            if (owned.size() != requestedIds.size()) {
                throw new AppException(ErrorCode.TAG_NOT_OWNED);
            }
        }

        // D7 — deleteMany + createMany, một transaction. flush() để lệnh DELETE chắc chắn chạy
        // TRƯỚC các INSERT bên dưới: cùng transaction, Hibernate có quyền sắp xếp lại thứ tự câu
        // lệnh, và INSERT chạy trước DELETE sẽ đụng UNIQUE (taskId, tagCategoryId) với đúng những
        // tag đang có sẵn — tức lượt "giữ nguyên một tag cũ, thêm một tag mới" sẽ vỡ.
        taskRepository.enableProperties(task.getId(), new String[]{"TAGS"});
        taskTagRepository.deleteByTaskId(task.getId());
        taskTagRepository.flush();

        if (!requestedIds.isEmpty()) {
            taskTagRepository.saveAll(requestedIds.stream()
                    .map(tagId -> TaskTag.builder().taskId(task.getId()).tagCategoryId(tagId).build())
                    .toList());
        }

        Map<String, TagCategory> byId = owned.stream()
                .collect(Collectors.toMap(TagCategory::getId, Function.identity()));
        // Giữ đúng thứ tự client gửi lên — dễ đoán hơn thứ tự do DB quyết.
        return requestedIds.stream()
                .map(byId::get)
                .map(TagCategoryResponse::fromEntity)
                .toList();
    }

    @Override
    public List<TagCategoryResponse> getTaskTags(String userId, String taskId) {
        // MEMBER — hệ cũ đã phải VÁ đúng chỗ này ("AUDIT R1 — HIGH fix #19",
        // `tag-actions.ts:184-196`): trước đó chỉ kiểm có session, nên bất kỳ ai đăng nhập cũng đọc
        // được tag của bất kỳ task nào chỉ bằng cách đoán id. Bản port bắt đầu từ trạng thái ĐÃ VÁ.
        // Being in the folder is not enough: an editor reads the tags of the tasks they may read, like every other task read.
        Task task = taskAccessGuard.loadTaskForCaller(userId, taskId, WorkspaceRole.MEMBER).task();
        startGate.requireOpen(userId, task);

        List<String> tagIds = taskTagRepository.findByTaskId(taskId).stream()
                .map(TaskTag::getTagCategoryId)
                .toList();
        if (tagIds.isEmpty()) {
            return List.of();
        }
        return tagCategoryRepository.findByIdIn(tagIds).stream()
                .map(TagCategoryResponse::fromEntity)
                .toList();
    }

    // ───────────────────────────────────────────────────────────────── helpers

    /**
     * Nạp {@code Task} rồi verify quyền trên workspace ĐỌC RA TỪ chính hàng đó.
     *
     * <p>⚠️ {@code Task.workspaceId} là nullable trong schema ({@code V1:1543}). Một task không
     * workspace không có trục tenant nào để verify, nên nó bị coi như không tồn tại — trả cùng lỗi
     * với id bịa, đúng pattern IDOR-generic của F04 (không tiết lộ task có tồn tại hay không).
     */
    /**
     * AF A2.3 (OPEN_ITEMS N44 (3)): bốn đường ghi tag (tạo/sửa/xoá danh mục, gắn tag lên task) chưa qua khoá ghi theo gói.
     * Đứng SAU verifyAccess (người ngoài workspace nhận lỗi quyền, không phải trạng thái gói của người khác).
     */
    private void assertWriteAllowedFor(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId)
                .map(xyz.hustlytasker.tenant.entity.Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.assertWriteAllowed(profileId);
    }

    private Task loadTaskWithAccess(String userId, String taskId, WorkspaceRole minRole) {
        Task task = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        if (task.getWorkspaceId() == null) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        workspaceAccessService.verifyAccess(userId, task.getWorkspaceId(), minRole);
        return task;
    }

    /**
     * "Defense-in-depth" của hệ cũ ({@code tag-actions.ts:109-110}, {@code :136-137}): ADMIN của
     * workspace vẫn KHÔNG sửa/xoá được tag của người khác. Thư viện tag là của từng người, không
     * phải tài sản chung của workspace.
     *
     * <p>OC A5 (OPEN_ITEMS N47-8): tag phải thuộc ĐÚNG workspace của route, nếu không thì như không tồn tại (404). Trước
     * đó chỉ so {@code userId} ⇒ ADMIN của W_A sửa/xoá được tag của mình ở W_B qua route W_A, kể cả sau khi đã rời W_B.
     */
    private TagCategory loadOwnedTag(String userId, String workspaceId, String tagId) {
        TagCategory tag = tagCategoryRepository.findById(tagId)
                .filter(t -> workspaceId.equals(t.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.TAG_NOT_FOUND));
        if (!userId.equals(tag.getUserId())) {
            // Cùng mã với "không tồn tại" thì tốt hơn cho việc chống dò, nhưng hệ cũ trả hai thông
            // điệp khác nhau ('Tag not found' vs 'Forbidden') và §1.1 giữ chữ người dùng đọc.
            throw new AppException(ErrorCode.TAG_NOT_OWNED);
        }
        return tag;
    }

    private String trimOrThrow(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new AppException(ErrorCode.TAG_NAME_EMPTY);
        }
        return trimmed;
    }

    /**
     * {@code TagCategory.profileId} là NOT NULL và phải lấy từ đâu đó.
     *
     * <p>⚠️ Hệ cũ lấy từ {@code User.profileId} ({@code tag-actions.ts:57-65}). Cột đó
     * <b>không bao giờ được ghi</b> trong repo Java ({@code grep setProfileId src/main/java} → 0),
     * nên port y nguyên sẽ làm {@code createTag} hỏng vĩnh viễn cho mọi user do hệ Java tạo — đúng
     * hình dạng {@code P6-3} (một đường code không bao giờ nhận được đầu vào hợp lệ). Lấy từ
     * {@code Workspace.profileId} — thứ {@code ProfileServiceImpl.createWorkspace} ghi thật. Xem
     * finding {@code P8-15}.
     *
     * <p>Cột đó cũng nullable, và một workspace chưa gắn profile thì không tạo tag được — dùng lại
     * {@code PAYROLL_PROFILE_UNRESOLVED} (1203, <i>"Workspace này chưa được gán vào Profile nào"</i>)
     * thay vì mint mã mới cho cùng một điều kiện, đúng nguyên tắc D4 của F13.
     */
    private String resolveProfileId(String workspaceId) {
        // Không có mã WORKSPACE_NOT_FOUND trong dự án này, và đó là có chủ đích: mọi đường không
        // với tới được một workspace đều trả WORKSPACE_ACCESS_DENIED (1103) để không phân biệt
        // "không tồn tại" với "không phải của bạn". Ở đây caller đã qua verifyAccess nên nhánh này
        // gần như không xảy ra — nó chỉ bắt được trường hợp workspace bị xoá giữa hai câu query.
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }
}
