package xyz.hustlytasker.discussion.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/** Request and response shapes of discussions (VX-D29 dock, VX-D30 page). */
public final class DiscussionDtos {

    private DiscussionDtos() {
    }

    /**
     * What a channel is. PROJECT: the team's talk about a project ("project:{clientId}"). CLIENT: a brand's
     * conversation its client also sees on the portal ("client:{clientId}"). DIRECT: two teammates ("dm:{userId}" —
     * the other person, as the caller sees it). GLOBAL: the whole agency team's channel ("global").
     */
    public enum ChannelKind { PROJECT, CLIENT, DIRECT, GLOBAL }

    /** A new message: text plus the teammates it @mentions and what it references with '#'. */
    public record PostMessageRequest(
            @NotNull(message = "body is required") @Size(max = 4000, message = "Tin nhắn tối đa 4.000 ký tự") String body,
            @Size(max = 20) List<String> mentionIds,
            @Size(max = 10) List<String> taskIds,
            @Size(max = 10) List<Integer> projectIds
    ) {
        public PostMessageRequest(String body, List<String> mentionIds, List<String> taskIds) {
            this(body, mentionIds, taskIds, null);
        }
    }

    public record Person(String userId, String name, String avatarUrl) {
    }

    /** A referenced task as it is now; {@code available} false once it's gone or moved out of the project. */
    public record TaskRef(String id, String title, String status, boolean available) {
    }

    /** A referenced brand/project as it is now. */
    public record ProjectRef(Integer id, String name, boolean available) {
    }

    /**
     * {@code author} is the teammate who wrote it; for a message the client wrote on the portal it is null and
     * {@code clientAuthor} names them (the guest's email, or the brand).
     */
    public record Message(
            String id,
            Person author,
            String clientAuthor,
            String body,
            LocalDateTime createdAt,
            boolean mine,
            List<Person> mentions,
            List<TaskRef> tasks,
            List<ProjectRef> projects
    ) {
    }

    /** A channel as the sidebar shows it. {@code guestsCanSee}: the client reads it too. */
    public record Channel(
            String key,
            ChannelKind kind,
            String title,
            boolean guestsCanSee,
            LocalDateTime lastMessageAt,
            String lastMessagePreview,
            long unread
    ) {
    }

    /**
     * A page of one channel, oldest first. {@code hasMore}: older messages exist (ask with {@code before}).
     * {@code unread} counts messages by others since the caller last read — as it was BEFORE this read.
     * {@code projectId}/{@code projectName} are the channel's client (null for a direct message) — the dock reads them.
     */
    public record Thread(
            Integer projectId,
            String projectName,
            Channel channel,
            List<Message> messages,
            boolean hasMore,
            LocalDateTime lastReadAt,
            long unread
    ) {
    }

    /** A message in a cross-channel feed (Threads, Activity, search), with where it was said. */
    public record FeedItem(Channel channel, Message message) {
    }

    public record Feed(List<FeedItem> items, boolean hasMore) {
    }

    public record Unread(long count) {
    }
}
