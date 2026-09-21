package xyz.hustlytasker.discussion.service;

import xyz.hustlytasker.discussion.dto.DiscussionDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * VX-D29/D30 — the team's discussions. Every call: team of the agency (ProfileRole USER+). A channel is named by its key
 * ("project:{clientId}", "client:{brandId}", "dm:{userId}"); a key the caller can't use is simply not found.
 */
public interface DiscussionService {

    /** Channels with messages the caller can see, newest activity first, with unread counts. */
    List<DiscussionDtos.Channel> channels(String callerUserId, String profileId);

    /**
     * One channel. {@code after} (polling) = messages at or after that instant, oldest first; otherwise the newest page,
     * or the page older than {@code before}.
     */
    DiscussionDtos.Thread thread(String callerUserId, String profileId, String channelKey,
                                 LocalDateTime before, LocalDateTime after);

    DiscussionDtos.Message post(String callerUserId, String profileId, String channelKey,
                                DiscussionDtos.PostMessageRequest request);

    /** Its author only. */
    void delete(String callerUserId, String profileId, String channelKey, String messageId);

    /** Everything in the channel up to now is read. */
    void markRead(String callerUserId, String profileId, String channelKey);

    DiscussionDtos.Unread unread(String callerUserId, String profileId, String channelKey);

    /** Threads: messages that @mention the caller, newest first. */
    DiscussionDtos.Feed mentions(String callerUserId, String profileId, LocalDateTime before);

    /** Activity: the newest messages across every channel the caller can see. */
    DiscussionDtos.Feed activity(String callerUserId, String profileId, LocalDateTime before);

    /** Messages whose text contains {@code query} (at least 2 characters), newest first. */
    DiscussionDtos.Feed search(String callerUserId, String profileId, String query);
}
