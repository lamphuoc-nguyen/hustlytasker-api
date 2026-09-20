package xyz.hustlytasker.hq.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.hq.dto.request.CreateHqBoardRequest;
import xyz.hustlytasker.hq.dto.request.CreateHqItemRequest;
import xyz.hustlytasker.hq.dto.request.HqFolderRequest;
import xyz.hustlytasker.hq.dto.request.HqStageRequest;
import xyz.hustlytasker.hq.dto.request.MoveHqItemRequest;
import xyz.hustlytasker.hq.dto.request.UpdateHqBoardRequest;
import xyz.hustlytasker.hq.dto.request.UpdateHqItemRequest;
import xyz.hustlytasker.hq.dto.response.HqBoardContentResponse;
import xyz.hustlytasker.hq.dto.response.HqBoardResponse;
import xyz.hustlytasker.hq.dto.response.HqFolderResponse;
import xyz.hustlytasker.hq.dto.response.HqItemResponse;
import xyz.hustlytasker.hq.dto.response.HqOverviewResponse;
import xyz.hustlytasker.hq.dto.response.HqStageResponse;
import xyz.hustlytasker.hq.entity.HqBoard;
import xyz.hustlytasker.hq.entity.HqFolder;
import xyz.hustlytasker.hq.entity.HqItem;
import xyz.hustlytasker.hq.entity.HqStage;
import xyz.hustlytasker.hq.repository.HqBoardRepository;
import xyz.hustlytasker.hq.repository.HqFolderRepository;
import xyz.hustlytasker.hq.repository.HqItemRepository;
import xyz.hustlytasker.hq.repository.HqStageRepository;
import xyz.hustlytasker.hq.service.HqService;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class HqServiceImpl implements HqService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** Generous for a team's handbooks; the caps stop a runaway script, not a real agency. */
    static final int MAX_BOARDS = 200;
    static final int MAX_FOLDERS = 50;
    static final int MAX_STAGES_PER_BOARD = 20;
    static final int MAX_ITEMS_PER_BOARD = 500;

    /** What a new board starts as — the design's three columns, renamable like any other. */
    private static final List<String> DEFAULT_STAGES = List.of("To do", "In progress", "Done");

    private final ProfileAccessService profileAccessService;
    private final ProfileAccessRepository profileAccessRepository;
    private final ProfileQuotaPort profileQuotaPort;
    private final HqBoardRepository boardRepository;
    private final HqFolderRepository folderRepository;
    private final HqStageRepository stageRepository;
    private final HqItemRepository itemRepository;
    private final UserRepository userRepository;

    /** Who is asking: their id and whether they administer the agency (may edit anyone's board or folder). */
    private record Caller(String userId, boolean admin) {
        boolean mayEdit(String createdById) {
            return admin || userId.equals(createdById);
        }
    }

    private Caller team(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.USER);
        ProfileRole role = profileAccessRepository.findByUserIdAndProfileId(callerUserId, profileId)
                .map(ProfileAccess::getRole).orElse(ProfileRole.USER);
        return new Caller(callerUserId, role.isAtLeast(ProfileRole.ADMIN));
    }

    private Caller teamWriting(String callerUserId, String profileId) {
        Caller caller = team(callerUserId, profileId);
        profileQuotaPort.assertWriteAllowed(profileId);
        return caller;
    }

    @Override
    @Transactional(readOnly = true)
    public HqOverviewResponse overview(String callerUserId, String profileId) {
        Caller caller = team(callerUserId, profileId);
        List<HqBoard> boards = boardRepository.findByProfileIdOrderByUpdatedAtDesc(profileId);
        Map<String, Long> perFolder = boards.stream()
                .filter(b -> b.getFolderId() != null)
                .collect(Collectors.groupingBy(HqBoard::getFolderId, Collectors.counting()));
        Map<String, User> people = people(boards.stream().map(HqBoard::getCreatedById).toList());
        Map<String, Long> itemsPerBoard = boards.isEmpty() ? Map.of()
                : itemRepository.findByProfileIdAndBoardIdIn(profileId, boards.stream().map(HqBoard::getId).toList())
                        .stream().collect(Collectors.groupingBy(HqItem::getBoardId, Collectors.counting()));
        return new HqOverviewResponse(
                folderRepository.findByProfileIdOrderByNameAsc(profileId).stream()
                        .map(f -> toFolder(f, perFolder.getOrDefault(f.getId(), 0L).intValue(), caller))
                        .toList(),
                boards.stream()
                        .map(b -> toBoard(b, people, caller, itemsPerBoard.getOrDefault(b.getId(), 0L).intValue()))
                        .toList());
    }

    @Override
    @Transactional(readOnly = true)
    public HqBoardResponse getBoard(String callerUserId, String profileId, String boardId) {
        Caller caller = team(callerUserId, profileId);
        HqBoard board = loadBoard(profileId, boardId);
        return toBoard(board, people(List.of(Objects.toString(board.getCreatedById(), ""))), caller, itemCount(profileId, boardId));
    }

    @Override
    @Transactional
    public HqBoardResponse createBoard(String callerUserId, String profileId, CreateHqBoardRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        if (boardRepository.countByProfileId(profileId) >= MAX_BOARDS) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        String folderId = blankToNull(request.folderId());
        if (folderId != null) {
            loadFolder(profileId, folderId);
        }
        HqBoard board = boardRepository.saveAndFlush(HqBoard.builder()
                .profileId(profileId)
                .folderId(folderId)
                .name(request.name().trim())
                .description(blankToNull(request.description()))
                .createdById(callerUserId)
                .build());
        for (int i = 0; i < DEFAULT_STAGES.size(); i++) {
            stageRepository.save(HqStage.builder()
                    .profileId(profileId).boardId(board.getId()).name(DEFAULT_STAGES.get(i)).sortOrder(i).build());
        }
        AUDIT_LOG.info("event=HQ_BOARD_CREATE userId={} profileId={} boardId={}", callerUserId, profileId, board.getId());
        return toBoard(board, people(List.of(callerUserId)), caller, 0);
    }

    @Override
    @Transactional
    public HqBoardResponse updateBoard(String callerUserId, String profileId, String boardId, UpdateHqBoardRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqBoard board = loadBoard(profileId, boardId);
        requireEditor(caller, board.getCreatedById());
        if (request.isNameProvided()) {
            String name = request.getName() == null ? "" : request.getName().trim();
            if (name.isEmpty()) {
                throw new AppException(ErrorCode.HQ_NAME_REQUIRED);
            }
            board.setName(name);
        }
        if (request.isDescriptionProvided()) {
            board.setDescription(blankToNull(request.getDescription()));
        }
        if (request.isFolderIdProvided()) {
            String folderId = blankToNull(request.getFolderId());
            if (folderId != null) {
                loadFolder(profileId, folderId);
            }
            board.setFolderId(folderId);
        }
        HqBoard saved = boardRepository.saveAndFlush(board);
        return toBoard(saved, people(List.of(Objects.toString(saved.getCreatedById(), ""))), caller,
                itemCount(profileId, saved.getId()));
    }

    @Override
    @Transactional
    public void deleteBoard(String callerUserId, String profileId, String boardId) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqBoard board = loadBoard(profileId, boardId);
        requireEditor(caller, board.getCreatedById());
        boardRepository.delete(board);
        AUDIT_LOG.info("event=HQ_BOARD_DELETE userId={} profileId={} boardId={}", callerUserId, profileId, boardId);
    }

    @Override
    @Transactional
    public HqFolderResponse createFolder(String callerUserId, String profileId, HqFolderRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        if (folderRepository.countByProfileId(profileId) >= MAX_FOLDERS) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        HqFolder folder = saveUniquelyNamed(HqFolder.builder()
                .profileId(profileId).name(request.name().trim()).createdById(callerUserId).build());
        return toFolder(folder, 0, caller);
    }

    @Override
    @Transactional
    public HqFolderResponse renameFolder(String callerUserId, String profileId, String folderId, HqFolderRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqFolder folder = loadFolder(profileId, folderId);
        requireEditor(caller, folder.getCreatedById());
        folder.setName(request.name().trim());
        HqFolder saved = saveUniquelyNamed(folder);
        return toFolder(saved, (int) boardRepository.countByProfileIdAndFolderId(profileId, folderId), caller);
    }

    @Override
    @Transactional
    public void deleteFolder(String callerUserId, String profileId, String folderId) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqFolder folder = loadFolder(profileId, folderId);
        requireEditor(caller, folder.getCreatedById());
        // ON DELETE SET NULL un-files the boards.
        folderRepository.delete(folder);
        AUDIT_LOG.info("event=HQ_FOLDER_DELETE userId={} profileId={} folderId={}", callerUserId, profileId, folderId);
    }

    // ─── VX-D22: a board's stages and items

    @Override
    @Transactional(readOnly = true)
    public HqBoardContentResponse content(String callerUserId, String profileId, String boardId) {
        Caller caller = team(callerUserId, profileId);
        HqBoard board = loadBoard(profileId, boardId);
        List<HqItem> items = itemRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId);
        Map<String, User> people = people(Stream.concat(
                        items.stream().flatMap(i -> Stream.of(i.getAssigneeId(), i.getCreatedById())),
                        Stream.of(board.getCreatedById()))
                .toList());
        return new HqBoardContentResponse(
                toBoard(board, people, caller, items.size()),
                stageRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId).stream()
                        .map(HqServiceImpl::toStage).toList(),
                items.stream().map(i -> toItem(i, people, caller)).toList());
    }

    @Override
    @Transactional
    public HqStageResponse addStage(String callerUserId, String profileId, String boardId, HqStageRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqBoard board = loadBoard(profileId, boardId);
        requireEditor(caller, board.getCreatedById());
        List<HqStage> stages = stageRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId);
        if (stages.size() >= MAX_STAGES_PER_BOARD) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        return toStage(stageRepository.saveAndFlush(HqStage.builder()
                .profileId(profileId).boardId(boardId).name(request.name().trim()).sortOrder(stages.size()).build()));
    }

    @Override
    @Transactional
    public HqStageResponse renameStage(String callerUserId, String profileId, String stageId, HqStageRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqStage stage = loadStage(profileId, stageId);
        requireEditor(caller, loadBoard(profileId, stage.getBoardId()).getCreatedById());
        stage.setName(request.name().trim());
        return toStage(stageRepository.saveAndFlush(stage));
    }

    @Override
    @Transactional
    public void deleteStage(String callerUserId, String profileId, String stageId) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqStage stage = loadStage(profileId, stageId);
        requireEditor(caller, loadBoard(profileId, stage.getBoardId()).getCreatedById());
        List<HqStage> stages = stageRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(
                profileId, stage.getBoardId());
        if (stages.size() <= 1) {
            // An item must sit on a stage, so the last one can't go while the board exists.
            throw new AppException(ErrorCode.HQ_LAST_STAGE);
        }
        int index = stages.indexOf(stage);
        HqStage neighbour = stages.get(index == 0 ? 1 : index - 1);
        List<HqItem> moving = itemRepository.findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(profileId, stageId);
        if (!moving.isEmpty()) {
            List<HqItem> target = itemRepository.findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(
                    profileId, neighbour.getId());
            int next = target.size();
            for (HqItem item : moving) {
                item.setStageId(neighbour.getId());
                item.setSortOrder(next++);
            }
            itemRepository.saveAll(moving);
            itemRepository.flush();
        }
        stageRepository.delete(stage);
        AUDIT_LOG.info("event=HQ_STAGE_DELETE userId={} profileId={} stageId={} movedItems={}",
                callerUserId, profileId, stageId, moving.size());
    }

    @Override
    @Transactional
    public HqItemResponse createItem(String callerUserId, String profileId, String boardId, CreateHqItemRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        loadBoard(profileId, boardId);
        HqStage stage = loadStage(profileId, request.stageId());
        if (!stage.getBoardId().equals(boardId)) {
            throw new AppException(ErrorCode.HQ_STAGE_NOT_FOUND);
        }
        if (itemCount(profileId, boardId) >= MAX_ITEMS_PER_BOARD) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        String assigneeId = requireTeammate(profileId, blankToNull(request.assigneeId()));
        int position = itemRepository.findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(profileId, stage.getId()).size();
        HqItem item = itemRepository.saveAndFlush(HqItem.builder()
                .profileId(profileId).boardId(boardId).stageId(stage.getId())
                .title(request.title().trim()).notes(blankToNull(request.notes()))
                .assigneeId(assigneeId).sortOrder(position).createdById(callerUserId)
                .build());
        return toItem(item, people(List.of(callerUserId, Objects.toString(assigneeId, ""))), caller);
    }

    @Override
    @Transactional
    public HqItemResponse updateItem(String callerUserId, String profileId, String itemId, UpdateHqItemRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqItem item = loadItem(profileId, itemId);
        if (request.isTitleProvided()) {
            String title = request.getTitle() == null ? "" : request.getTitle().trim();
            if (title.isEmpty()) {
                throw new AppException(ErrorCode.HQ_NAME_REQUIRED);
            }
            item.setTitle(title);
        }
        if (request.isNotesProvided()) {
            item.setNotes(blankToNull(request.getNotes()));
        }
        if (request.isAssigneeIdProvided()) {
            item.setAssigneeId(requireTeammate(profileId, blankToNull(request.getAssigneeId())));
        }
        HqItem saved = itemRepository.saveAndFlush(item);
        return toItem(saved, people(List.of(Objects.toString(saved.getCreatedById(), ""),
                Objects.toString(saved.getAssigneeId(), ""))), caller);
    }

    @Override
    @Transactional
    public HqItemResponse moveItem(String callerUserId, String profileId, String itemId, MoveHqItemRequest request) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqItem item = loadItem(profileId, itemId);
        HqStage stage = loadStage(profileId, request.stageId());
        if (!stage.getBoardId().equals(item.getBoardId())) {
            throw new AppException(ErrorCode.HQ_STAGE_NOT_FOUND);
        }
        String fromStageId = item.getStageId();
        // Renumber the target stage with the item dropped in at `position`; a move out also closes the gap it left.
        List<HqItem> target = new ArrayList<>(itemRepository
                .findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(profileId, stage.getId()));
        target.removeIf(i -> i.getId().equals(itemId));
        item.setStageId(stage.getId());
        target.add(Math.min(request.position(), target.size()), item);
        for (int i = 0; i < target.size(); i++) {
            target.get(i).setSortOrder(i);
        }
        itemRepository.saveAll(target);
        if (!fromStageId.equals(stage.getId())) {
            List<HqItem> source = itemRepository
                    .findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(profileId, fromStageId);
            for (int i = 0; i < source.size(); i++) {
                source.get(i).setSortOrder(i);
            }
            itemRepository.saveAll(source);
        }
        itemRepository.flush();
        return toItem(item, people(List.of(Objects.toString(item.getCreatedById(), ""),
                Objects.toString(item.getAssigneeId(), ""))), caller);
    }

    @Override
    @Transactional
    public void deleteItem(String callerUserId, String profileId, String itemId) {
        Caller caller = teamWriting(callerUserId, profileId);
        HqItem item = loadItem(profileId, itemId);
        requireEditor(caller, item.getCreatedById());
        itemRepository.delete(item);
        AUDIT_LOG.info("event=HQ_ITEM_DELETE userId={} profileId={} itemId={}", callerUserId, profileId, itemId);
    }

    // ─── helpers

    private HqBoard loadBoard(String profileId, String boardId) {
        return boardRepository.findByIdAndProfileId(boardId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_BOARD_NOT_FOUND));
    }

    private HqStage loadStage(String profileId, String stageId) {
        return stageRepository.findByIdAndProfileId(stageId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_STAGE_NOT_FOUND));
    }

    private HqItem loadItem(String profileId, String itemId) {
        return itemRepository.findByIdAndProfileId(itemId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_ITEM_NOT_FOUND));
    }

    private int itemCount(String profileId, String boardId) {
        return itemRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId).size();
    }

    /** An assignee has to be on this agency's team — otherwise the card names someone who can't even open HQ. */
    private String requireTeammate(String profileId, String userId) {
        if (userId == null) {
            return null;
        }
        boolean onTeam = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .map(access -> access.getRole().isAtLeast(ProfileRole.USER))
                .orElse(false);
        if (!onTeam) {
            throw new AppException(ErrorCode.HQ_ASSIGNEE_NOT_ON_TEAM);
        }
        return userId;
    }

    private HqFolder loadFolder(String profileId, String folderId) {
        return folderRepository.findByIdAndProfileId(folderId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_FOLDER_NOT_FOUND));
    }

    private static void requireEditor(Caller caller, String createdById) {
        if (!caller.mayEdit(createdById)) {
            throw new AppException(ErrorCode.HQ_NOT_EDITOR);
        }
    }

    /** The unique (profile, lower(name)) index is the arbiter — a concurrent twin answers 409, not 500. */
    private HqFolder saveUniquelyNamed(HqFolder folder) {
        try {
            return folderRepository.saveAndFlush(folder);
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.HQ_FOLDER_NAME_TAKEN);
        }
    }

    private Map<String, User> people(Collection<String> userIds) {
        List<String> ids = userIds.stream().filter(id -> id != null && !id.isEmpty()).distinct().toList();
        return ids.isEmpty() ? Map.of() : userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
    }

    private static HqBoardResponse toBoard(HqBoard b, Map<String, User> people, Caller caller, int itemCount) {
        return new HqBoardResponse(
                b.getId(), b.getName(), b.getDescription(), b.getFolderId(), person(b.getCreatedById(), people),
                b.getCreatedAt(), b.getUpdatedAt(), itemCount, caller.mayEdit(b.getCreatedById()));
    }

    private static HqStageResponse toStage(HqStage s) {
        return new HqStageResponse(s.getId(), s.getName(), s.getSortOrder());
    }

    private static HqItemResponse toItem(HqItem i, Map<String, User> people, Caller caller) {
        return new HqItemResponse(
                i.getId(), i.getStageId(), i.getTitle(), i.getNotes(),
                person(i.getAssigneeId(), people), person(i.getCreatedById(), people),
                i.getSortOrder(), i.getCreatedAt(), i.getUpdatedAt(), caller.mayEdit(i.getCreatedById()));
    }

    /** Null for "nobody", and for an account that no longer exists. */
    private static HqBoardResponse.Person person(String userId, Map<String, User> people) {
        User u = userId == null ? null : people.get(userId);
        return u == null ? null : new HqBoardResponse.Person(u.getId(),
                u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername(),
                u.getAvatarUrl());
    }

    private static HqFolderResponse toFolder(HqFolder f, int boardCount, Caller caller) {
        return new HqFolderResponse(f.getId(), f.getName(), boardCount, caller.mayEdit(f.getCreatedById()));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
