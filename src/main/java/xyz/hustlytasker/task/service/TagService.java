package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.CreateTagRequest;
import xyz.hustlytasker.task.dto.request.SetTaskTagsRequest;
import xyz.hustlytasker.task.dto.request.UpdateTagRequest;
import xyz.hustlytasker.task.dto.response.TagCategoryResponse;

import java.util.List;

/**
 * P8 Giai đoạn E — thư viện tag ({@code TagCategory}) và gán tag cho task ({@code TaskTag}).
 *
 * <h2>⚠️ Bảng quyền — hai mức KHÁC NHAU, và checklist ghi nhầm thành một</h2>
 * Mục E6 viết <i>"GET/POST/PATCH/DELETE tag — guard verifyWorkspaceAccess(workspaceId, ADMIN)"</i>,
 * tức áp ADMIN cho cả đọc. Hệ cũ <b>không</b> làm thế:
 *
 * <table border="1">
 *   <caption>Guard thật của hệ cũ</caption>
 *   <tr><th>Hành động</th><th>Guard</th><th>Nguồn</th></tr>
 *   <tr><td>{@code getTagsForUser}</td><td><b>MEMBER</b></td><td>{@code tag-actions.ts:17}</td></tr>
 *   <tr><td>{@code createTag}</td><td>ADMIN</td><td>{@code tag-actions.ts:48}</td></tr>
 *   <tr><td>{@code updateTag}</td><td>ADMIN + phải là tag của chính mình</td><td>{@code :96,110}</td></tr>
 *   <tr><td>{@code deleteTag}</td><td>ADMIN + phải là tag của chính mình</td><td>{@code :123,137}</td></tr>
 *   <tr><td>{@code setTaskTags}</td><td>ADMIN</td><td>{@code tag-actions.ts:145}</td></tr>
 *   <tr><td>{@code getTaskTags}</td><td><b>MEMBER</b></td><td>{@code tag-actions.ts:194}</td></tr>
 * </table>
 *
 * <p>D6 nói đúng — nhưng nó nói về <b>{@code createTag}</b> (msg#29 của sequence diagram vẽ đúng
 * luồng tạo tag). E6 mở rộng câu đó ra cả bốn động từ, và với hai đường ĐỌC thì đó là <b>SIẾT</b>
 * quyền: một MEMBER hôm nay xem được thư viện tag và tag của task sẽ mất quyền đó. §1.1 cấm.
 * Đã build theo bảng trên; xem finding {@code P8-14}.
 */
public interface TagService {

    /** E6 — thư viện tag của chính người gọi trong một workspace. Guard: <b>MEMBER</b>. */
    List<TagCategoryResponse> getTagsForUser(String userId, String workspaceId);

    /** E6/E7 — tạo tag. Guard: <b>ADMIN</b>. Trần 15/tài khoản + guard trùng tên không phân biệt hoa thường. */
    TagCategoryResponse createTag(String userId, String workspaceId, CreateTagRequest request);

    /** E6 — đổi tên tag. Guard: <b>ADMIN</b> + tag phải thuộc chính người gọi. */
    TagCategoryResponse updateTag(String userId, String workspaceId, String tagId, UpdateTagRequest request);

    /** E6 — xoá tag. Guard: <b>ADMIN</b> + tag phải thuộc chính người gọi. */
    void deleteTag(String userId, String workspaceId, String tagId);

    /** E8 — THAY THẾ toàn bộ tập tag của một task (D7). Guard: <b>ADMIN</b> của workspace chứa task. */
    List<TagCategoryResponse> setTaskTags(String userId, String taskId, SetTaskTagsRequest request);

    /** E8 — tag hiện có của một task. Guard: <b>MEMBER</b> của workspace chứa task. */
    List<TagCategoryResponse> getTaskTags(String userId, String taskId);
}
