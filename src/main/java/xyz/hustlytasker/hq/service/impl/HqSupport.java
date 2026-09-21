package xyz.hustlytasker.hq.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.hq.dto.response.HqBoardResponse;
import xyz.hustlytasker.hq.dto.response.HqItemResponse;
import xyz.hustlytasker.hq.entity.HqActivityKind;
import xyz.hustlytasker.hq.entity.HqBoard;
import xyz.hustlytasker.hq.entity.HqItem;
import xyz.hustlytasker.hq.entity.HqItemActivity;
import xyz.hustlytasker.hq.repository.HqBoardRepository;
import xyz.hustlytasker.hq.repository.HqItemActivityRepository;
import xyz.hustlytasker.hq.repository.HqItemRepository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What both HQ services share: who the caller is on the team, loading rows of this agency only, people for display,
 * and the item history. One copy, so the board list and the item page can't drift on a rule.
 */
@Component
@RequiredArgsConstructor
class HqSupport {

    /** The same person's document edits within this window read as one line of history, not one per autosave. */
    private static final Duration EDIT_COALESCE_WINDOW = Duration.ofMinutes(15);

    private final ProfileAccessService profileAccessService;
    private final ProfileAccessRepository profileAccessRepository;
    private final ProfileQuotaPort profileQuotaPort;
    private final HqBoardRepository boardRepository;
    private final HqItemRepository itemRepository;
    private final HqItemActivityRepository activityRepository;
    private final UserRepository userRepository;

    /** Who is asking: their id and whether they administer the agency (may edit anyone's board, folder or item). */
    record Caller(String userId, boolean admin) {
        boolean mayEdit(String createdById) {
            return admin || userId.equals(createdById);
        }
    }

    /** Team access (ProfileRole USER+) — a client-role member or an outsider gets the generic profile denial. */
    Caller team(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.USER);
        ProfileRole role = profileAccessRepository.findByUserIdAndProfileId(callerUserId, profileId)
                .map(ProfileAccess::getRole).orElse(ProfileRole.USER);
        return new Caller(callerUserId, role.isAtLeast(ProfileRole.ADMIN));
    }

    /** {@link #team} plus the plan's write lock. */
    Caller teamWriting(String callerUserId, String profileId) {
        Caller caller = team(callerUserId, profileId);
        profileQuotaPort.assertWriteAllowed(profileId);
        return caller;
    }

    static void requireEditor(Caller caller, String createdById) {
        if (!caller.mayEdit(createdById)) {
            throw new AppException(ErrorCode.HQ_NOT_EDITOR);
        }
    }

    HqBoard loadBoard(String profileId, String boardId) {
        return boardRepository.findByIdAndProfileId(boardId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_BOARD_NOT_FOUND));
    }

    HqItem loadItem(String profileId, String itemId) {
        return itemRepository.findByIdAndProfileId(itemId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_ITEM_NOT_FOUND));
    }

    /** Whether {@code userId} is on this agency's team (USER and up). */
    boolean onTeam(String profileId, String userId) {
        return profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .map(access -> access.getRole().isAtLeast(ProfileRole.USER))
                .orElse(false);
    }

    /** An assignee has to be on this agency's team — otherwise the card names someone who can't even open HQ. */
    String requireTeammate(String profileId, String userId) {
        if (userId == null) {
            return null;
        }
        if (!onTeam(profileId, userId)) {
            throw new AppException(ErrorCode.HQ_ASSIGNEE_NOT_ON_TEAM);
        }
        return userId;
    }

    Map<String, User> people(Collection<String> userIds) {
        List<String> ids = userIds.stream().filter(id -> id != null && !id.isEmpty()).distinct().toList();
        return ids.isEmpty() ? Map.of() : userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
    }

    /** Null for "nobody", and for an account that no longer exists. */
    static HqBoardResponse.Person person(String userId, Map<String, User> people) {
        User u = userId == null ? null : people.get(userId);
        return u == null ? null : new HqBoardResponse.Person(u.getId(), displayName(u), u.getAvatarUrl());
    }

    static String displayName(User u) {
        return u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername();
    }

    static HqItemResponse toItem(HqItem i, Map<String, User> people, Caller caller) {
        return new HqItemResponse(
                i.getId(), i.getStageId(), i.getTitle(), i.getNotes(),
                person(i.getAssigneeId(), people), person(i.getCreatedById(), people),
                i.getSortOrder(), i.getDueDate(), i.getFields() == null ? List.of() : i.getFields(),
                i.getCreatedAt(), i.getUpdatedAt(), caller.mayEdit(i.getCreatedById()));
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ─── history

    void record(String profileId, String itemId, String actorId, HqActivityKind kind, String detail) {
        activityRepository.save(HqItemActivity.builder()
                .profileId(profileId).itemId(itemId).actorId(actorId).kind(kind.name()).detail(detail).build());
    }

    /** Autosave writes often; the history keeps one "edited the document" per person per 15 minutes. */
    void recordDocumentEdit(String profileId, String itemId, String actorId, LocalDateTime now) {
        boolean sameStretch = activityRepository.findFirstByProfileIdAndItemIdOrderByCreatedAtDesc(profileId, itemId)
                .filter(last -> HqActivityKind.DOCUMENT_EDITED.name().equals(last.getKind()))
                .filter(last -> actorId.equals(last.getActorId()))
                .filter(last -> last.getCreatedAt().isAfter(now.minus(EDIT_COALESCE_WINDOW)))
                .isPresent();
        if (!sameStretch) {
            record(profileId, itemId, actorId, HqActivityKind.DOCUMENT_EDITED, null);
        }
    }
}
