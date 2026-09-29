package xyz.hustlytasker.notification.dto.response;

import lombok.Builder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.regex.Pattern;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;

import java.time.LocalDateTime;

/**
 * F12 — một dòng trong panel chuông (msg#37).
 *
 * <p><b>CỐ Ý KHÔNG trả về:</b> {@code emailSentAt}/{@code pushSentAt} (sổ sách giao nhận nội bộ — người dùng
 * không hỏi "email này đã gửi chưa", và để lộ nó biến endpoint đọc thành cách dò xem cổng email đang gác ai),
 * {@code metadata} (chưa có người đọc trong pha này, xem javadoc {@link Notification} — trả ra một khối jsonb
 * thô là hứa một hợp đồng chưa ai định nghĩa), và {@code userId} (luôn là chính người gọi; trả lại chỉ tạo ra
 * một field mà client có thể tưởng là lọc được theo).
 *
 * <p>{@code taskId} thì CÓ trả — panel cần nó để bấm vào là mở đúng task.
 *
 * <p>{@code link} (Velox HQ, V37): an in-app path for a notification that isn't about a task — today only
 * {@code HQ_ITEM_UPDATED} → {@code /dashboard/hq/{board}/items/{item}}. Built here from the two ids in metadata (never
 * the raw jsonb), and only when both look like ids, so a malformed row can't become an arbitrary path.
 */
@Builder
public record NotificationResponse(
        String id,
        NotificationType type,
        String title,
        String body,
        String actorId,
        String taskId,
        String link,
        boolean isRead,
        boolean isArchived,
        LocalDateTime createdAt
) {
    public static NotificationResponse fromEntity(Notification n) {
        return NotificationResponse.builder()
                .id(n.getId())
                .type(n.getType())
                .title(n.getTitle())
                .body(n.getBody())
                .actorId(n.getActorId())
                .taskId(n.getTaskId())
                .link(linkOf(n))
                .isRead(n.isRead())
                .isArchived(n.isArchived())
                .createdAt(n.getCreatedAt())
                .build();
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9-]{1,64}$");

    /** A discussion channel key a link may carry: "client:12", "dm:<id>" or the agency's "global". */
    private static final java.util.regex.Pattern CHANNEL =
            java.util.regex.Pattern.compile("(client:\\d{1,10}|dm:[A-Za-z0-9-]{1,64}|global)");

    private static String linkOf(Notification n) {
        if (n.getMetadata() == null) {
            return null;
        }
        if (n.getType() == NotificationType.DISCUSSION_MENTION) {
            // VX-D29: a project's team channel opens the project page with its dock; VX-D30: a client conversation or
            // a direct message opens the Discussions page on it. Only a number, or a key of the known shape, goes in.
            try {
                JsonNode meta = JSON.readTree(n.getMetadata());
                JsonNode project = meta.path("clientId");
                if (project.isIntegralNumber()) {
                    return "/dashboard/projects/" + project.asLong() + "?discussion=1";
                }
                String channel = meta.path("channel").asString("");
                return CHANNEL.matcher(channel).matches() ? "/dashboard/discussions?channel=" + channel : null;
            } catch (RuntimeException e) {
                return null;
            }
        }
        if (n.getType() != NotificationType.HQ_ITEM_UPDATED) {
            return null;
        }
        try {
            JsonNode meta = JSON.readTree(n.getMetadata());
            String board = meta.path("hqBoardId").asString("");
            String item = meta.path("hqItemId").asString("");
            return ID.matcher(board).matches() && ID.matcher(item).matches()
                    ? "/dashboard/hq/" + board + "/items/" + item : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
