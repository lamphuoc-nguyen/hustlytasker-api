package xyz.hustlytasker.discussion.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.discussion.api.ClientConversationPort;
import xyz.hustlytasker.discussion.dto.DiscussionDtos;
import xyz.hustlytasker.discussion.dto.DiscussionDtos.ChannelKind;
import xyz.hustlytasker.discussion.entity.ProjectDiscussionRead;
import xyz.hustlytasker.discussion.entity.ProjectMessage;
import xyz.hustlytasker.discussion.repository.ProjectDiscussionReadRepository;
import xyz.hustlytasker.discussion.repository.ProjectMessageRepository;
import xyz.hustlytasker.discussion.service.DiscussionService;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * VX-D29/D30. Three kinds of channel share one table: a project's team channel and a brand's client conversation
 * (client id + audience), and direct messages (a sorted pair of user ids). Text is stored as typed and rendered as
 * text — nothing here is HTML. The portal writes into a brand's client conversation through
 * {@link ClientConversationPort}; nothing else a client can reach reads this table.
 */
@Service
@RequiredArgsConstructor
public class DiscussionServiceImpl implements DiscussionService, ClientConversationPort {

    private static final String TEAM = "TEAM";
    private static final String CLIENT = "CLIENT";
    private static final int PAGE = 40;
    /** An open channel polls; one answer never carries more than this. */
    private static final int POLL_LIMIT = 100;
    private static final int FEED = 30;
    /** No project has this id: keeps a feed query's {@code projectIds} non-empty for an admin or a task-less editor. */
    private static final int NO_PROJECT = -1;
    private static final LocalDateTime EPOCH = LocalDateTime.of(1970, 1, 1, 0, 0);
    /**
     * The agency-wide team channel ("Global"). It is keyed like a direct message — by dmKey, with no client — under a
     * key no DM can have (a DM key is always two ids joined by ':'), so it needs no schema of its own.
     */
    static final String GLOBAL_KEY = "global";
    private static final String GLOBAL_TITLE = "Global";

    private final ProfileAccessService profileAccessService;
    private final ProfileAccessRepository profileAccessRepository;
    private final ProfileQuotaPort profileQuotaPort;
    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;
    private final WorkspaceRepository workspaceRepository;
    private final UserRepository userRepository;
    private final ProjectMessageRepository messageRepository;
    private final ProjectDiscussionReadRepository readRepository;
    private final NotificationActionsService notificationActionsService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * A resolved channel. The query half that doesn't apply carries a sentinel (-1 / ""), never null — see the
     * repository.
     */
    private record Ch(ChannelKind kind, Integer clientId, String audience, String dmKey, String otherUserId, String title) {
        /** Keyed by dmKey rather than a client: a direct message, or the agency's Global channel. */
        boolean dm() {
            return kind == ChannelKind.DIRECT || kind == ChannelKind.GLOBAL;
        }

        Integer qClient() {
            return dm() ? -1 : clientId;
        }

        String qDm() {
            return dm() ? dmKey : "";
        }

        String key() {
            return switch (kind) {
                case PROJECT -> "project:" + clientId;
                case CLIENT -> "client:" + clientId;
                case DIRECT -> "dm:" + otherUserId;
                case GLOBAL -> GLOBAL_KEY;
            };
        }
    }

    private static Ch globalChannel() {
        return new Ch(ChannelKind.GLOBAL, null, TEAM, GLOBAL_KEY, null, GLOBAL_TITLE);
    }

    // ─── channels

    @Override
    @Transactional(readOnly = true)
    public List<DiscussionDtos.Channel> channels(String callerUserId, String profileId) {
        team(callerUserId, profileId);
        List<Object[]> rows = messageRepository.findChannels(profileId, callerUserId + ":%", "%:" + callerUserId);
        Map<Integer, Client> clients = clientsById(profileId, rows.stream()
                .map(r -> (Integer) r[0]).filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<String, User> users = usersById(rows.stream().map(r -> (String) r[2]).filter(Objects::nonNull)
                .filter(k -> !GLOBAL_KEY.equals(k)).map(k -> other(k, callerUserId)).collect(Collectors.toSet()));

        // Editor scope: an editor lists the general channel, their DMs and their own projects' team channels.
        Set<Integer> scope = editorProjects(callerUserId, profileId);
        List<DiscussionDtos.Channel> out = new ArrayList<>();
        for (Object[] r : rows) {
            Integer clientId = (Integer) r[0];
            String dmKey = (String) r[2];
            Ch ch;
            if (GLOBAL_KEY.equals(dmKey)) {
                ch = globalChannel();
            } else if (dmKey != null) {
                String other = other(dmKey, callerUserId);
                ch = new Ch(ChannelKind.DIRECT, null, TEAM, dmKey, other, name(users.get(other)));
            } else {
                Client c = clients.get(clientId);
                if (c == null) {
                    continue; // a deleted project's history stays in the table, not in the list
                }
                boolean clientSide = CLIENT.equals(r[1]);
                if (!editorSees(scope, clientId, (String) r[1])) {
                    continue;
                }
                ch = new Ch(clientSide ? ChannelKind.CLIENT : ChannelKind.PROJECT, clientId, (String) r[1], null, null,
                        c.getName());
            }
            ProjectMessage last = messageRepository.findPageBefore(profileId, ch.dm(), ch.qClient(), ch.audience(),
                    ch.qDm(), LocalDateTime.now(clock).plusMinutes(1), PageRequest.of(0, 1)).stream().findFirst().orElse(null);
            out.add(new DiscussionDtos.Channel(ch.key(), ch.kind(), ch.title(), CLIENT.equals(ch.audience()),
                    (LocalDateTime) r[3], last == null ? null : preview(last.getBody()),
                    messageRepository.countUnread(profileId, ch.dm(), ch.qClient(), ch.audience(), ch.qDm(),
                            callerUserId, lastRead(profileId, ch, callerUserId))));
        }
        out.sort(Comparator.comparing(DiscussionDtos.Channel::lastMessageAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public DiscussionDtos.Thread thread(String callerUserId, String profileId, String channelKey,
                                        LocalDateTime before, LocalDateTime after) {
        team(callerUserId, profileId);
        Ch ch = resolve(callerUserId, profileId, channelKey);

        List<ProjectMessage> rows;
        boolean hasMore = false;
        if (after != null) {
            rows = messageRepository.findSince(profileId, ch.dm(), ch.qClient(), ch.audience(), ch.qDm(), after,
                    PageRequest.of(0, POLL_LIMIT));
        } else {
            List<ProjectMessage> page = new ArrayList<>(messageRepository.findPageBefore(profileId, ch.dm(), ch.qClient(),
                    ch.audience(), ch.qDm(), before != null ? before : LocalDateTime.now(clock).plusMinutes(1),
                    PageRequest.of(0, PAGE + 1)));
            hasMore = page.size() > PAGE;
            rows = new ArrayList<>(page.subList(0, Math.min(PAGE, page.size())));
            Collections.reverse(rows);
        }

        LocalDateTime lastReadAt = readRepositoryFind(profileId, ch, callerUserId)
                .map(ProjectDiscussionRead::getLastReadAt).orElse(null);
        long unread = messageRepository.countUnread(profileId, ch.dm(), ch.qClient(), ch.audience(), ch.qDm(),
                callerUserId, lastReadAt != null ? lastReadAt : EPOCH);
        DiscussionDtos.Channel channel = new DiscussionDtos.Channel(ch.key(), ch.kind(), ch.title(),
                CLIENT.equals(ch.audience()), null, null, unread);
        return new DiscussionDtos.Thread(ch.dm() ? null : ch.clientId(), ch.dm() ? null : ch.title(), channel,
                toMessages(profileId, rows, callerUserId, editorProjects(callerUserId, profileId)), hasMore, lastReadAt,
                unread);
    }

    @Override
    @Transactional
    public DiscussionDtos.Message post(String callerUserId, String profileId, String channelKey,
                                       DiscussionDtos.PostMessageRequest request) {
        team(callerUserId, profileId);
        profileQuotaPort.assertWriteAllowed(profileId);
        Ch ch = resolve(callerUserId, profileId, channelKey);

        String body = cleanBody(request.body());
        // Mentions: teammates only, never the author — and in a direct message only the other person, so a third
        // teammate is never pointed at a conversation they can't open. Editor scope, same reason: in a project or
        // client channel only someone who may open it (the notice carries the message's text). Anything else is
        // dropped, not refused.
        List<String> mentions = distinct(request.mentionIds()).stream()
                .filter(id -> !id.equals(callerUserId))
                .filter(id -> switch (ch.kind()) {
                    case DIRECT -> id.equals(ch.otherUserId());
                    case GLOBAL -> onTeam(profileId, id);
                    case PROJECT, CLIENT -> onTeam(profileId, id)
                            && editorSees(editorProjects(id, profileId), ch.clientId(), ch.audience());
                })
                .toList();
        // References, editor scope included: a reference echoes the task's title and live status, or the project's
        // name, back to everyone in the channel — an editor may only point at what they may see themselves (their own
        // tasks, their own projects). Otherwise Global or a DM would list any task or client of the agency, one id at a
        // time. Same answer as an id that doesn't exist.
        Set<Integer> scope = editorProjects(callerUserId, profileId);
        List<String> taskIds = distinct(request.taskIds());
        if (!taskIds.isEmpty() && referencable(profileId, ch, taskIds).values().stream()
                .filter(t -> taskVisible(scope, t, callerUserId)).count() != taskIds.size()) {
            throw new AppException(ErrorCode.DISCUSSION_BAD_REFERENCE);
        }
        List<Integer> projectIds = request.projectIds() == null ? List.of()
                : request.projectIds().stream().filter(Objects::nonNull).distinct().toList();
        if (!projectIds.isEmpty() && clientsById(profileId, projectIds).keySet().stream()
                .filter(id -> scope == null || scope.contains(id)).count() != projectIds.size()) {
            throw new AppException(ErrorCode.DISCUSSION_BAD_REFERENCE);
        }

        ProjectMessage message = messageRepository.saveAndFlush(ProjectMessage.builder()
                .profileId(profileId)
                .clientId(ch.dm() ? null : ch.clientId())
                .dmKey(ch.dm() ? ch.dmKey() : null)
                .audience(ch.audience())
                .authorKind(TEAM)
                .authorId(callerUserId)
                .body(body)
                .mentions(mentions.isEmpty() ? null : mentions)
                .taskRefs(taskIds.isEmpty() ? null : taskIds)
                .clientRefs(projectIds.isEmpty() ? null : projectIds)
                .createdAt(LocalDateTime.now(clock))
                .build());
        // Writing is reading: your own message never shows as unread, and neither does what came before it.
        touchRead(profileId, ch, callerUserId, message.getCreatedAt());

        if (!mentions.isEmpty()) {
            User author = userRepository.findById(callerUserId).orElse(null);
            String who = author == null ? "A teammate" : name(author);
            String where = switch (ch.kind()) {
                case PROJECT -> "in " + ch.title();
                case CLIENT -> "in the " + ch.title() + " client conversation";
                case DIRECT -> "in a direct message";
                case GLOBAL -> "in Global";
            };
            notificationActionsService.createBulkInternal(mentions, new CreateNotificationParams(
                    null, NotificationType.DISCUSSION_MENTION, who + " mentioned you " + where, preview(body),
                    callerUserId, null, metadata(profileId, ch, message.getId(), callerUserId)));
        }
        return toMessages(profileId, List.of(message), callerUserId, scope).getFirst();
    }

    @Override
    @Transactional
    public void delete(String callerUserId, String profileId, String channelKey, String messageId) {
        team(callerUserId, profileId);
        profileQuotaPort.assertWriteAllowed(profileId);
        Ch ch = resolve(callerUserId, profileId, channelKey);
        ProjectMessage message = messageRepository.findInChannel(messageId, profileId, ch.dm(), ch.qClient(),
                        ch.audience(), ch.qDm())
                .orElseThrow(() -> new AppException(ErrorCode.DISCUSSION_MESSAGE_NOT_FOUND));
        if (!callerUserId.equals(message.getAuthorId())) {
            throw new AppException(ErrorCode.DISCUSSION_NOT_AUTHOR);
        }
        message.setDeletedAt(LocalDateTime.now(clock));
        messageRepository.save(message);
    }

    @Override
    @Transactional
    public void markRead(String callerUserId, String profileId, String channelKey) {
        team(callerUserId, profileId);
        touchRead(profileId, resolve(callerUserId, profileId, channelKey), callerUserId, LocalDateTime.now(clock));
    }

    @Override
    @Transactional(readOnly = true)
    public DiscussionDtos.Unread unread(String callerUserId, String profileId, String channelKey) {
        team(callerUserId, profileId);
        Ch ch = resolve(callerUserId, profileId, channelKey);
        return new DiscussionDtos.Unread(messageRepository.countUnread(profileId, ch.dm(), ch.qClient(), ch.audience(),
                ch.qDm(), callerUserId, lastRead(profileId, ch, callerUserId)));
    }

    // ─── feeds

    @Override
    @Transactional(readOnly = true)
    public DiscussionDtos.Feed mentions(String callerUserId, String profileId, LocalDateTime before) {
        team(callerUserId, profileId);
        String meJson = objectMapper.writeValueAsString(List.of(callerUserId));
        Set<Integer> scope = editorProjects(callerUserId, profileId);
        return feed(profileId, messageRepository.findMentions(profileId, meJson, callerUserId + ":%",
                "%:" + callerUserId, scope == null, queryProjects(scope),
                before != null ? before : LocalDateTime.now(clock).plusMinutes(1), FEED + 1), callerUserId, scope);
    }

    @Override
    @Transactional(readOnly = true)
    public DiscussionDtos.Feed activity(String callerUserId, String profileId, LocalDateTime before) {
        team(callerUserId, profileId);
        Set<Integer> scope = editorProjects(callerUserId, profileId);
        return feed(profileId, messageRepository.findActivity(profileId, callerUserId + ":%", "%:" + callerUserId,
                scope == null, queryProjects(scope), before != null ? before : LocalDateTime.now(clock).plusMinutes(1),
                PageRequest.of(0, FEED + 1)), callerUserId, scope);
    }

    @Override
    @Transactional(readOnly = true)
    public DiscussionDtos.Feed search(String callerUserId, String profileId, String query) {
        team(callerUserId, profileId);
        String q = query == null ? "" : query.strip().toLowerCase(java.util.Locale.ROOT);
        if (q.length() < 2) {
            return new DiscussionDtos.Feed(List.of(), false);
        }
        String pattern = "%" + q.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        Set<Integer> scope = editorProjects(callerUserId, profileId);
        return feed(profileId, messageRepository.search(profileId, callerUserId + ":%", "%:" + callerUserId,
                scope == null, queryProjects(scope), pattern, PageRequest.of(0, FEED + 1)), callerUserId, scope);
    }

    // ─── the portal's side (ClientConversationPort)

    @Override
    @Transactional(readOnly = true)
    public ClientConversationPort.Page read(String profileId, Integer brandId, LocalDateTime before) {
        Ch ch = clientChannel(profileId, brandId);
        List<ProjectMessage> page = new ArrayList<>(messageRepository.findPageBefore(profileId, false, ch.clientId(),
                CLIENT, "", before != null ? before : LocalDateTime.now(clock).plusMinutes(1),
                PageRequest.of(0, PAGE + 1)));
        boolean hasMore = page.size() > PAGE;
        List<ProjectMessage> rows = new ArrayList<>(page.subList(0, Math.min(PAGE, page.size())));
        Collections.reverse(rows);
        Map<String, User> users = usersById(rows.stream().map(ProjectMessage::getAuthorId).filter(Objects::nonNull)
                .collect(Collectors.toSet()));
        return new ClientConversationPort.Page(rows.stream().map(m -> toPortal(m, users)).toList(), hasMore);
    }

    @Override
    @Transactional
    public PortalMessage post(String profileId, Integer brandId, String shareLinkId, String authorLabel, String body) {
        Ch ch = clientChannel(profileId, brandId);
        ProjectMessage message = messageRepository.saveAndFlush(ProjectMessage.builder()
                .profileId(profileId)
                .clientId(ch.clientId())
                .audience(CLIENT)
                .authorKind(CLIENT)
                .viaShareLinkId(shareLinkId)
                .authorLabel(authorLabel)
                .body(cleanBody(body))
                .createdAt(LocalDateTime.now(clock))
                .build());
        return toPortal(message, Map.of());
    }

    private static PortalMessage toPortal(ProjectMessage m, Map<String, User> users) {
        boolean fromClient = CLIENT.equals(m.getAuthorKind());
        String author = fromClient ? m.getAuthorLabel() : name(users.get(m.getAuthorId()));
        return new PortalMessage(m.getId(), m.getBody(), m.getCreatedAt(), fromClient, author);
    }

    // ─── helpers

    /** Team access (ProfileRole USER+): a client-role member or an outsider gets the generic profile denial. */
    private void team(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.USER);
    }

    private boolean onTeam(String profileId, String userId) {
        return profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .map(ProfileAccess::getRole).filter(r -> r.isAtLeast(ProfileRole.USER)).isPresent();
    }

    /**
     * Editor scope: {@code null} for an agency admin (every channel). Otherwise the projects an editor has a live task
     * in, in any of this agency's workspaces, plus each one's brand — the only project channels they see. Derived from
     * their assigned tasks, like the Projects tree.
     */
    private Set<Integer> editorProjects(String callerUserId, String profileId) {
        boolean admin = profileAccessRepository.findByUserIdAndProfileId(callerUserId, profileId)
                .map(ProfileAccess::getRole).filter(r -> r.isAtLeast(ProfileRole.ADMIN)).isPresent();
        if (admin) {
            return null;
        }
        Set<Integer> projects = new java.util.HashSet<>();
        for (Workspace workspace : workspaceRepository.findByProfileIdIn(List.of(profileId))) {
            projects.addAll(taskRepository.findAssignedClientIds(workspace.getId(), callerUserId));
        }
        Set<Integer> brands = clientRepository.findAllById(projects).stream()
                .filter(c -> profileId.equals(c.getProfileId()))
                .map(Client::getParentId).filter(Objects::nonNull).collect(Collectors.toSet());
        projects.addAll(brands);
        return projects;
    }

    /**
     * Editor scope for one project or client channel, given {@link #editorProjects}: an admin ({@code null}) sees
     * every one; an editor only their projects' team channels — the conversation with the client is the agency's.
     */
    private static boolean editorSees(Set<Integer> scope, Integer clientId, String audience) {
        return scope == null || (!CLIENT.equals(audience) && scope.contains(clientId));
    }

    /**
     * Editor scope for a referenced task: an admin sees every one; an editor only a task assigned to them — what the
     * task board shows them (the marketplace pool is a workspace's, and an editor here is not necessarily its member).
     */
    private static boolean taskVisible(Set<Integer> scope, Task task, String callerUserId) {
        return scope == null || callerUserId.equals(task.getAssigneeId());
    }

    /** {@link #editorProjects} as a feed query's {@code projectIds}: never empty (see the repository). */
    private static Set<Integer> queryProjects(Set<Integer> scope) {
        Set<Integer> ids = new HashSet<>(scope == null ? Set.of() : scope);
        ids.add(NO_PROJECT);
        return ids;
    }

    /** A channel key the caller may use in this agency; anything else is not found (never "forbidden"). */
    private Ch resolve(String callerUserId, String profileId, String key) {
        if (key == null) {
            throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
        }
        if (GLOBAL_KEY.equals(key)) {
            return globalChannel();
        }
        int colon = key.indexOf(':');
        String kind = colon < 0 ? "" : key.substring(0, colon);
        String id = colon < 0 ? "" : key.substring(colon + 1);
        switch (kind) {
            case "project" -> {
                Client c = project(profileId, parseId(id));
                // Editor scope: another project's channel answers like one that doesn't exist.
                Set<Integer> scope = editorProjects(callerUserId, profileId);
                if (scope != null && !scope.contains(c.getId())) {
                    throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
                }
                return new Ch(ChannelKind.PROJECT, c.getId(), TEAM, null, null, c.getName());
            }
            case "client" -> {
                // Editor scope: the conversation with the client is the agency's — admins only.
                if (editorProjects(callerUserId, profileId) != null) {
                    throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
                }
                return clientChannel(profileId, parseId(id));
            }
            case "dm" -> {
                if (id.isBlank() || id.equals(callerUserId) || id.contains(":") || !onTeam(profileId, id)) {
                    throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
                }
                String dmKey = callerUserId.compareTo(id) < 0 ? callerUserId + ":" + id : id + ":" + callerUserId;
                User other = userRepository.findById(id).orElse(null);
                return new Ch(ChannelKind.DIRECT, null, TEAM, dmKey, id, name(other));
            }
            default -> throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
        }
    }

    /**
     * A brand's client conversation — only on a client's brand: portal links are issued for brands, and an internal
     * brand (VX-E01) has no client to talk to.
     */
    private Ch clientChannel(String profileId, Integer brandId) {
        Client c = project(profileId, brandId);
        if (c.getParentId() != null || c.getBrandKind() == xyz.hustlytasker.client.entity.BrandKind.INTERNAL) {
            throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
        }
        return new Ch(ChannelKind.CLIENT, c.getId(), CLIENT, null, null, c.getName());
    }

    private static Integer parseId(String id) {
        try {
            return Integer.valueOf(id);
        } catch (NumberFormatException e) {
            throw new AppException(ErrorCode.DISCUSSION_CHANNEL_NOT_FOUND);
        }
    }

    /** The project in this agency, alive — a foreign or deleted one is simply not found. */
    private Client project(String profileId, Integer projectId) {
        return clientRepository.findByIdAndProfileId(projectId, profileId)
                .filter(c -> c.getDeletedAt() == null)
                .orElseThrow(() -> new AppException(ErrorCode.DISCUSSION_PROJECT_NOT_FOUND));
    }

    private Map<Integer, Client> clientsById(String profileId, Collection<Integer> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return clientRepository.findAllById(ids).stream()
                .filter(c -> profileId.equals(c.getProfileId()) && c.getDeletedAt() == null)
                .collect(Collectors.toMap(Client::getId, Function.identity()));
    }

    private Map<String, User> usersById(Collection<String> ids) {
        return ids.isEmpty() ? Map.of() : userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
    }

    /**
     * Of these tasks, the ones this channel may reference: in a workspace of the agency, and — in a project or client
     * channel — filed under that project or one of its campaigns.
     */
    private Map<String, Task> referencable(String profileId, Ch ch, Collection<String> taskIds) {
        Map<String, Task> inAgency = tasksInAgency(profileId, taskIds);
        if (ch.dm()) {
            return inAgency;
        }
        Set<Integer> scope = clientRepository.findPortalScope(ch.clientId(), profileId).stream()
                .map(Client::getId).collect(Collectors.toSet());
        scope.add(ch.clientId());
        return inAgency.values().stream().filter(t -> scope.contains(t.getClientId()))
                .collect(Collectors.toMap(Task::getId, Function.identity()));
    }

    private Map<String, Task> tasksInAgency(String profileId, Collection<String> taskIds) {
        if (taskIds.isEmpty()) {
            return Map.of();
        }
        List<Task> tasks = taskRepository.findAllById(taskIds);
        Set<String> workspaceIds = tasks.stream().map(Task::getWorkspaceId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<String> agencyWorkspaces = workspaceRepository.findAllById(workspaceIds).stream()
                .filter(w -> profileId.equals(w.getProfileId())).map(Workspace::getId).collect(Collectors.toSet());
        return tasks.stream().filter(t -> agencyWorkspaces.contains(t.getWorkspaceId()))
                .collect(Collectors.toMap(Task::getId, Function.identity()));
    }

    private java.util.Optional<ProjectDiscussionRead> readRepositoryFind(String profileId, Ch ch, String userId) {
        return ch.dm()
                ? readRepository.findByProfileIdAndDmKeyAndUserId(profileId, ch.dmKey(), userId)
                : readRepository.findByProfileIdAndClientIdAndAudienceAndUserId(profileId, ch.clientId(), ch.audience(), userId);
    }

    private LocalDateTime lastRead(String profileId, Ch ch, String userId) {
        return readRepositoryFind(profileId, ch, userId).map(ProjectDiscussionRead::getLastReadAt).orElse(EPOCH);
    }

    private void touchRead(String profileId, Ch ch, String userId, LocalDateTime at) {
        ProjectDiscussionRead read = readRepositoryFind(profileId, ch, userId)
                .orElseGet(() -> ProjectDiscussionRead.builder().profileId(profileId).userId(userId)
                        .clientId(ch.dm() ? null : ch.clientId()).dmKey(ch.dm() ? ch.dmKey() : null)
                        .audience(ch.audience()).build());
        if (read.getLastReadAt() == null || read.getLastReadAt().isBefore(at)) {
            read.setLastReadAt(at);
            readRepository.save(read);
        }
    }

    private static String other(String dmKey, String me) {
        int colon = dmKey.indexOf(':');
        String a = dmKey.substring(0, colon);
        return a.equals(me) ? dmKey.substring(colon + 1) : a;
    }

    /**
     * A feed page: messages newest first with the channel each came from (cursor = the last one's time). {@code rows} is
     * one query's FEED + 1 rows, already narrowed to the caller's editor scope by the query itself
     * ({@code ProjectMessageRepository.IN_SCOPE}) — so a page is full whenever older readable messages exist, and the
     * extra row says there are more.
     */
    private DiscussionDtos.Feed feed(String profileId, List<ProjectMessage> rows, String callerUserId,
                                     Set<Integer> scope) {
        boolean hasMore = rows.size() > FEED;
        List<ProjectMessage> page = rows.subList(0, Math.min(FEED, rows.size()));
        Map<Integer, Client> clients = clientsById(profileId, page.stream().map(ProjectMessage::getClientId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<String, User> others = usersById(page.stream().map(ProjectMessage::getDmKey).filter(Objects::nonNull)
                .filter(k -> !GLOBAL_KEY.equals(k)).map(k -> other(k, callerUserId)).collect(Collectors.toSet()));
        List<DiscussionDtos.Message> messages = toMessages(profileId, page, callerUserId, scope);
        List<DiscussionDtos.FeedItem> items = new ArrayList<>();
        for (int i = 0; i < page.size(); i++) {
            ProjectMessage m = page.get(i);
            DiscussionDtos.Channel channel;
            if (GLOBAL_KEY.equals(m.getDmKey())) {
                channel = new DiscussionDtos.Channel(GLOBAL_KEY, ChannelKind.GLOBAL, GLOBAL_TITLE, false, null, null, 0);
            } else if (m.getDmKey() != null) {
                String other = other(m.getDmKey(), callerUserId);
                channel = new DiscussionDtos.Channel("dm:" + other, ChannelKind.DIRECT, name(others.get(other)), false,
                        null, null, 0);
            } else {
                Client c = clients.get(m.getClientId());
                if (c == null) {
                    continue;
                }
                boolean clientSide = CLIENT.equals(m.getAudience());
                channel = new DiscussionDtos.Channel((clientSide ? "client:" : "project:") + c.getId(),
                        clientSide ? ChannelKind.CLIENT : ChannelKind.PROJECT, c.getName(), clientSide, null, null, 0);
            }
            items.add(new DiscussionDtos.FeedItem(channel, messages.get(i)));
        }
        return new DiscussionDtos.Feed(items, hasMore);
    }

    /**
     * @param scope the reader's {@link #editorProjects}: for an editor, a reference to a task not theirs or a project not
     *              theirs shows as unavailable — whoever posted it, a reference never shows an editor more than their own
     *              board does (a title, a live status, a client's name)
     */
    private List<DiscussionDtos.Message> toMessages(String profileId, List<ProjectMessage> rows, String callerUserId,
                                                    Set<Integer> scope) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> userIds = new HashSet<>();
        Set<String> taskIds = new LinkedHashSet<>();
        Set<Integer> clientIds = new LinkedHashSet<>();
        for (ProjectMessage m : rows) {
            if (m.getAuthorId() != null) {
                userIds.add(m.getAuthorId());
            }
            if (m.getMentions() != null) {
                userIds.addAll(m.getMentions());
            }
            if (m.getTaskRefs() != null) {
                taskIds.addAll(m.getTaskRefs());
            }
            if (m.getClientRefs() != null) {
                clientIds.addAll(m.getClientRefs());
            }
        }
        Map<String, User> users = usersById(userIds);
        Map<String, Task> tasks = tasksInAgency(profileId, taskIds);
        Map<Integer, Client> clients = clientsById(profileId, clientIds);

        return rows.stream().map(m -> {
            boolean fromClient = CLIENT.equals(m.getAuthorKind());
            return new DiscussionDtos.Message(
                    m.getId(),
                    fromClient ? null : person(m.getAuthorId(), users),
                    fromClient ? (m.getAuthorLabel() == null ? "Client" : m.getAuthorLabel()) : null,
                    m.getBody(),
                    m.getCreatedAt(),
                    !fromClient && callerUserId.equals(m.getAuthorId()),
                    m.getMentions() == null ? List.of()
                            : m.getMentions().stream().map(id -> person(id, users)).filter(Objects::nonNull).toList(),
                    m.getTaskRefs() == null ? List.of() : m.getTaskRefs().stream().map(id -> {
                        Task t = tasks.get(id);
                        return t == null || Boolean.TRUE.equals(t.getIsArchived()) || !taskVisible(scope, t, callerUserId)
                                ? new DiscussionDtos.TaskRef(id, null, null, false)
                                : new DiscussionDtos.TaskRef(id, t.getTitle(), t.getStatus(), true);
                    }).toList(),
                    m.getClientRefs() == null ? List.of() : m.getClientRefs().stream().map(id -> {
                        Client c = clients.get(id);
                        return c == null || (scope != null && !scope.contains(id))
                                ? new DiscussionDtos.ProjectRef(id, null, false)
                                : new DiscussionDtos.ProjectRef(id, c.getName(), true);
                    }).toList());
        }).toList();
    }

    private static DiscussionDtos.Person person(String userId, Map<String, User> users) {
        if (userId == null) {
            return null;
        }
        User u = users.get(userId);
        return u == null ? new DiscussionDtos.Person(userId, "Former teammate", null)
                : new DiscussionDtos.Person(u.getId(), name(u), u.getAvatarUrl());
    }

    private static String name(User u) {
        if (u == null) {
            return "Former teammate";
        }
        return u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername();
    }

    private static String cleanBody(String raw) {
        String body = raw == null ? "" : raw.strip();
        if (body.isEmpty()) {
            throw new AppException(ErrorCode.DISCUSSION_BODY_REQUIRED);
        }
        if (body.length() > 4000) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        return body;
    }

    private static List<String> distinct(List<String> ids) {
        return ids == null ? List.of()
                : new ArrayList<>(ids.stream().filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    private static String preview(String body) {
        String flat = body.replaceAll("\\s+", " ");
        return flat.length() <= 140 ? flat : flat.substring(0, 139) + "…";
    }

    /** Where a mention notification opens: the project page's dock, or the Discussions page on that channel. */
    private String metadata(String profileId, Ch ch, String messageId, String authorId) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("profileId", profileId);
        if (ch.kind() == ChannelKind.PROJECT) {
            meta.put("clientId", ch.clientId());
        } else if (ch.kind() == ChannelKind.GLOBAL) {
            meta.put("channel", GLOBAL_KEY);
        } else {
            // The mentioned person opens the channel from their side: a DM is keyed by its other member — the author.
            meta.put("channel", ch.kind() == ChannelKind.CLIENT ? "client:" + ch.clientId() : "dm:" + authorId);
        }
        meta.put("projectMessageId", messageId);
        return objectMapper.writeValueAsString(meta);
    }
}
