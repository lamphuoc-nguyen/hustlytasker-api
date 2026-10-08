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
import xyz.hustlytasker.hq.entity.HqActivityKind;
import xyz.hustlytasker.hq.entity.HqField;
import xyz.hustlytasker.hq.entity.HqItem;
import xyz.hustlytasker.hq.entity.HqStage;
import xyz.hustlytasker.hq.entity.HqBoardMember;
import xyz.hustlytasker.hq.entity.HqBoardVisibility;
import xyz.hustlytasker.hq.repository.HqBoardMemberRepository;
import xyz.hustlytasker.hq.repository.HqBoardRepository;
import xyz.hustlytasker.hq.repository.HqFolderRepository;
import xyz.hustlytasker.hq.repository.HqItemRepository;
import xyz.hustlytasker.hq.repository.HqStageRepository;
import xyz.hustlytasker.hq.dto.request.SetHqBoardAccessRequest;
import xyz.hustlytasker.hq.dto.response.HqBoardAccessResponse;
import xyz.hustlytasker.hq.service.HqService;
import xyz.hustlytasker.hq.service.impl.HqSupport.Caller;
import xyz.hustlytasker.user.entity.User;

import static xyz.hustlytasker.hq.service.impl.HqSupport.blankToNull;
import static xyz.hustlytasker.hq.service.impl.HqSupport.person;
import static xyz.hustlytasker.hq.service.impl.HqSupport.requireEditor;
import static xyz.hustlytasker.hq.service.impl.HqSupport.toItem;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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

    private final HqSupport support;
    private final HqBoardRepository boardRepository;
    private final HqBoardMemberRepository boardMemberRepository;
    private final HqFolderRepository folderRepository;
    private final HqStageRepository stageRepository;
    private final HqItemRepository itemRepository;

    @Override
    @Transactional(readOnly = true)
    public HqOverviewResponse overview(String callerUserId, String profileId) {
        Caller caller = support.team(callerUserId, profileId);
        // VX-R14: a members-only board isn't on this list for anyone else — one query for the caller's memberships,
        // then the same rule HqSupport.canOpen applies, so the list and the board page can't disagree.
        Set<String> myBoardIds = boardMemberRepository.findByProfileIdAndUserId(profileId, callerUserId).stream()
                .map(HqBoardMember::getBoardId).collect(Collectors.toSet());
        List<HqBoard> boards = boardRepository.findByProfileIdOrderByUpdatedAtDesc(profileId).stream()
                .filter(b -> b.getVisibility() != HqBoardVisibility.MEMBERS
                        || caller.admin()
                        || callerUserId.equals(b.getCreatedById())
                        || myBoardIds.contains(b.getId()))
                .toList();
        Map<String, Integer> memberCounts = memberCounts(profileId, boards);
        Map<String, Long> perFolder = boards.stream()
                .filter(b -> b.getFolderId() != null)
                .collect(Collectors.groupingBy(HqBoard::getFolderId, Collectors.counting()));
        Map<String, User> people = support.people(boards.stream().map(HqBoard::getCreatedById).toList());
        Map<String, Long> itemsPerBoard = boards.isEmpty() ? Map.of()
                : itemRepository.findByProfileIdAndBoardIdIn(profileId, boards.stream().map(HqBoard::getId).toList())
                        .stream().collect(Collectors.groupingBy(HqItem::getBoardId, Collectors.counting()));
        return new HqOverviewResponse(
                folderRepository.findByProfileIdOrderByNameAsc(profileId).stream()
                        .map(f -> toFolder(f, perFolder.getOrDefault(f.getId(), 0L).intValue(), caller))
                        .toList(),
                boards.stream()
                        .map(b -> toBoard(b, people, caller, itemsPerBoard.getOrDefault(b.getId(), 0L).intValue(),
                                memberCounts.getOrDefault(b.getId(), 0)))
                        .toList());
    }

    @Override
    @Transactional(readOnly = true)
    public HqBoardResponse getBoard(String callerUserId, String profileId, String boardId) {
        Caller caller = support.team(callerUserId, profileId);
        HqBoard board = support.loadBoard(caller, profileId, boardId);
        return toBoard(board, support.people(List.of(Objects.toString(board.getCreatedById(), ""))), caller,
                itemCount(profileId, boardId), memberCount(profileId, boardId));
    }

    @Override
    @Transactional
    public HqBoardResponse createBoard(String callerUserId, String profileId, CreateHqBoardRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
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
        List<String> stages = requestedStages(request.stages());
        for (int i = 0; i < stages.size(); i++) {
            stageRepository.save(HqStage.builder()
                    .profileId(profileId).boardId(board.getId()).name(stages.get(i)).sortOrder(i).build());
        }
        AUDIT_LOG.info("event=HQ_BOARD_CREATE userId={} profileId={} boardId={}", callerUserId, profileId, board.getId());
        return toBoard(board, support.people(List.of(callerUserId)), caller, 0, 0);
    }

    /**
     * VX-R13 — the columns a new board starts with. A caller may name its own (the create screen's starting points);
     * anything blank is dropped and the board falls back to the default three, so a bad list can't make a column-less
     * board that {@code deleteStage}'s "at least one column" rule would then refuse to repair.
     */
    private static List<String> requestedStages(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            return DEFAULT_STAGES;
        }
        List<String> names = requested.stream()
                .map(name -> name == null ? "" : name.trim())
                .filter(name -> !name.isEmpty())
                .distinct()
                .limit(MAX_STAGES_PER_BOARD)
                .toList();
        return names.isEmpty() ? DEFAULT_STAGES : names;
    }

    @Override
    @Transactional
    public HqBoardResponse updateBoard(String callerUserId, String profileId, String boardId, UpdateHqBoardRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqBoard board = support.loadBoard(caller, profileId, boardId);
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
        return toBoard(saved, support.people(List.of(Objects.toString(saved.getCreatedById(), ""))), caller,
                itemCount(profileId, saved.getId()), memberCount(profileId, saved.getId()));
    }

    @Override
    @Transactional
    public void deleteBoard(String callerUserId, String profileId, String boardId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqBoard board = support.loadBoard(caller, profileId, boardId);
        requireEditor(caller, board.getCreatedById());
        boardRepository.delete(board);
        AUDIT_LOG.info("event=HQ_BOARD_DELETE userId={} profileId={} boardId={}", callerUserId, profileId, boardId);
    }

    @Override
    @Transactional(readOnly = true)
    public HqBoardAccessResponse boardAccess(String callerUserId, String profileId, String boardId) {
        Caller caller = support.team(callerUserId, profileId);
        // loadBoard applies the board's own rule: someone who can't open the board can't read its member list either.
        HqBoard board = support.loadBoard(caller, profileId, boardId);
        return accessResponse(profileId, board, caller);
    }

    @Override
    @Transactional
    public HqBoardAccessResponse setBoardAccess(String callerUserId, String profileId, String boardId,
                                                SetHqBoardAccessRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqBoard board = support.loadBoard(caller, profileId, boardId);
        requireEditor(caller, board.getCreatedById());

        List<String> wanted = request.visibility() == HqBoardVisibility.MEMBERS && request.memberIds() != null
                ? request.memberIds().stream().map(HqSupport::blankToNull).filter(Objects::nonNull).distinct().toList()
                : List.of();
        // Someone who isn't on the agency's team can't open HQ at all, so naming them would be a promise the login
        // screen breaks. Same guard as an item's assignee.
        wanted.forEach(userId -> support.requireTeammate(profileId, userId));

        board.setVisibility(request.visibility());
        boardRepository.saveAndFlush(board);

        // The list is saved whole: drop whoever left it, add whoever is new, leave the rest (and their createdAt) alone.
        List<HqBoardMember> existing = boardMemberRepository.findByProfileIdAndBoardId(profileId, boardId);
        Set<String> keep = new LinkedHashSet<>(wanted);
        List<String> gone = existing.stream().map(HqBoardMember::getUserId).filter(id -> !keep.contains(id)).toList();
        if (!gone.isEmpty()) {
            boardMemberRepository.deleteByBoardIdAndUserIdIn(boardId, gone);
        }
        Set<String> already = existing.stream().map(HqBoardMember::getUserId).collect(Collectors.toSet());
        keep.stream().filter(id -> !already.contains(id)).forEach(id -> boardMemberRepository.save(HqBoardMember.builder()
                .profileId(profileId).boardId(boardId).userId(id).build()));

        AUDIT_LOG.info("event=HQ_BOARD_ACCESS userId={} profileId={} boardId={} visibility={} members={}",
                callerUserId, profileId, boardId, request.visibility(), keep.size());
        return accessResponse(profileId, support.loadBoard(caller, profileId, boardId), caller);
    }

    /**
     * The member list plus everyone the rule lets in anyway. Both are shown, because a board whose creator believes it
     * is private while two admins can read it is exactly the misunderstanding this screen exists to prevent.
     */
    private HqBoardAccessResponse accessResponse(String profileId, HqBoard board, Caller caller) {
        List<String> memberIds = boardMemberRepository.findByProfileIdAndBoardId(profileId, board.getId()).stream()
                .map(HqBoardMember::getUserId).toList();
        List<String> alwaysIds = Stream.concat(support.agencyAdminIds(profileId).stream(),
                        Stream.ofNullable(board.getCreatedById()))
                .distinct().toList();
        Map<String, User> people = support.people(Stream.concat(memberIds.stream(), alwaysIds.stream()).toList());
        return new HqBoardAccessResponse(
                board.getId(), board.getName(), board.getVisibility(),
                memberIds.stream().map(id -> person(id, people)).filter(Objects::nonNull).toList(),
                alwaysIds.stream().map(id -> person(id, people)).filter(Objects::nonNull).toList(),
                caller.mayEdit(board.getCreatedById()));
    }

    @Override
    @Transactional
    public HqFolderResponse createFolder(String callerUserId, String profileId, HqFolderRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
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
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqFolder folder = loadFolder(profileId, folderId);
        requireEditor(caller, folder.getCreatedById());
        folder.setName(request.name().trim());
        HqFolder saved = saveUniquelyNamed(folder);
        return toFolder(saved, (int) boardRepository.countByProfileIdAndFolderId(profileId, folderId), caller);
    }

    @Override
    @Transactional
    public void deleteFolder(String callerUserId, String profileId, String folderId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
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
        Caller caller = support.team(callerUserId, profileId);
        HqBoard board = support.loadBoard(caller, profileId, boardId);
        List<HqItem> items = itemRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId);
        Map<String, User> people = support.people(Stream.concat(
                        items.stream().flatMap(i -> Stream.of(i.getAssigneeId(), i.getCreatedById())),
                        Stream.of(board.getCreatedById()))
                .toList());
        return new HqBoardContentResponse(
                toBoard(board, people, caller, items.size(), memberCount(profileId, boardId)),
                stageRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId).stream()
                        .map(HqServiceImpl::toStage).toList(),
                items.stream().map(i -> toItem(i, people, caller)).toList());
    }

    @Override
    @Transactional
    public HqStageResponse addStage(String callerUserId, String profileId, String boardId, HqStageRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqBoard board = support.loadBoard(caller, profileId, boardId);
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
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqStage stage = loadStage(profileId, stageId);
        requireEditor(caller, support.loadBoard(caller, profileId, stage.getBoardId()).getCreatedById());
        stage.setName(request.name().trim());
        return toStage(stageRepository.saveAndFlush(stage));
    }

    @Override
    @Transactional
    public void deleteStage(String callerUserId, String profileId, String stageId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqStage stage = loadStage(profileId, stageId);
        requireEditor(caller, support.loadBoard(caller, profileId, stage.getBoardId()).getCreatedById());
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
        Caller caller = support.teamWriting(callerUserId, profileId);
        support.loadBoard(caller, profileId, boardId);
        HqStage stage = loadStage(profileId, request.stageId());
        if (!stage.getBoardId().equals(boardId)) {
            throw new AppException(ErrorCode.HQ_STAGE_NOT_FOUND);
        }
        if (itemCount(profileId, boardId) >= MAX_ITEMS_PER_BOARD) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        String assigneeId = support.requireTeammate(profileId, blankToNull(request.assigneeId()));
        int position = itemRepository.findByProfileIdAndStageIdOrderBySortOrderAscCreatedAtAsc(profileId, stage.getId()).size();
        HqItem item = itemRepository.saveAndFlush(HqItem.builder()
                .profileId(profileId).boardId(boardId).stageId(stage.getId())
                .title(request.title().trim()).notes(blankToNull(request.notes()))
                .assigneeId(assigneeId).sortOrder(position).createdById(callerUserId)
                .build());
        support.record(profileId, item.getId(), callerUserId, HqActivityKind.CREATED, stage.getName());
        return toItem(item, support.people(List.of(callerUserId, Objects.toString(assigneeId, ""))), caller);
    }

    @Override
    @Transactional
    public HqItemResponse updateItem(String callerUserId, String profileId, String itemId, UpdateHqItemRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqItem item = support.loadItem(caller, profileId, itemId);
        if (request.isTitleProvided()) {
            String title = request.getTitle() == null ? "" : request.getTitle().trim();
            if (title.isEmpty()) {
                throw new AppException(ErrorCode.HQ_NAME_REQUIRED);
            }
            if (!title.equals(item.getTitle())) {
                item.setTitle(title);
                support.record(profileId, itemId, callerUserId, HqActivityKind.RENAMED, title);
            }
        }
        if (request.isNotesProvided()) {
            item.setNotes(blankToNull(request.getNotes()));
        }
        if (request.isAssigneeIdProvided()) {
            String assigneeId = support.requireTeammate(profileId, blankToNull(request.getAssigneeId()));
            if (!Objects.equals(assigneeId, item.getAssigneeId())) {
                item.setAssigneeId(assigneeId);
                HqBoardResponse.Person who = assigneeId == null ? null : person(assigneeId, support.people(List.of(assigneeId)));
                support.record(profileId, itemId, callerUserId, HqActivityKind.ASSIGNED, who == null ? null : who.name());
            }
        }
        if (request.isDueDateProvided() && !Objects.equals(request.getDueDate(), item.getDueDate())) {
            item.setDueDate(request.getDueDate());
            support.record(profileId, itemId, callerUserId, HqActivityKind.DUE_DATE,
                    request.getDueDate() == null ? null : request.getDueDate().toString());
        }
        if (request.isFieldsProvided()) {
            List<HqField> fields = request.getFields() == null ? List.of() : request.getFields().stream()
                    .map(f -> new HqField(f.label().trim(), f.value() == null ? "" : f.value().trim()))
                    .toList();
            if (!fields.equals(item.getFields() == null ? List.of() : item.getFields())) {
                item.setFields(fields.isEmpty() ? null : fields);
                support.record(profileId, itemId, callerUserId, HqActivityKind.FIELDS, null);
            }
        }
        HqItem saved = itemRepository.saveAndFlush(item);
        return toItem(saved, support.people(List.of(Objects.toString(saved.getCreatedById(), ""),
                Objects.toString(saved.getAssigneeId(), ""))), caller);
    }

    @Override
    @Transactional
    public HqItemResponse moveItem(String callerUserId, String profileId, String itemId, MoveHqItemRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqItem item = support.loadItem(caller, profileId, itemId);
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
        if (!fromStageId.equals(stage.getId())) {
            support.record(profileId, itemId, callerUserId, HqActivityKind.MOVED, stage.getName());
        }
        return toItem(item, support.people(List.of(Objects.toString(item.getCreatedById(), ""),
                Objects.toString(item.getAssigneeId(), ""))), caller);
    }

    @Override
    @Transactional
    public void deleteItem(String callerUserId, String profileId, String itemId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqItem item = support.loadItem(caller, profileId, itemId);
        requireEditor(caller, item.getCreatedById());
        itemRepository.delete(item);
        AUDIT_LOG.info("event=HQ_ITEM_DELETE userId={} profileId={} itemId={}", callerUserId, profileId, itemId);
    }

    // ─── helpers

    private HqStage loadStage(String profileId, String stageId) {
        return stageRepository.findByIdAndProfileId(stageId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_STAGE_NOT_FOUND));
    }

    private int itemCount(String profileId, String boardId) {
        return itemRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId).size();
    }

    private HqFolder loadFolder(String profileId, String folderId) {
        return folderRepository.findByIdAndProfileId(folderId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_FOLDER_NOT_FOUND));
    }

    /** The unique (profile, lower(name)) index is the arbiter — a concurrent twin answers 409, not 500. */
    private HqFolder saveUniquelyNamed(HqFolder folder) {
        try {
            return folderRepository.saveAndFlush(folder);
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.HQ_FOLDER_NAME_TAKEN);
        }
    }

    private static HqBoardResponse toBoard(HqBoard b, Map<String, User> people, Caller caller, int itemCount,
                                           int memberCount) {
        return new HqBoardResponse(
                b.getId(), b.getName(), b.getDescription(), b.getFolderId(), person(b.getCreatedById(), people),
                b.getCreatedAt(), b.getUpdatedAt(), itemCount, caller.mayEdit(b.getCreatedById()),
                b.getVisibility(), memberCount);
    }

    /** 0 for a TEAM board — the list is only meaningful while the board is members-only. */
    private int memberCount(String profileId, String boardId) {
        return boardMemberRepository.findByProfileIdAndBoardId(profileId, boardId).size();
    }

    /** How many people are named on each members-only board, in one query for the whole list. */
    private Map<String, Integer> memberCounts(String profileId, List<HqBoard> boards) {
        List<String> restricted = boards.stream()
                .filter(b -> b.getVisibility() == HqBoardVisibility.MEMBERS)
                .map(HqBoard::getId)
                .toList();
        if (restricted.isEmpty()) {
            return Map.of();
        }
        return boardMemberRepository.findByProfileIdAndBoardIdIn(profileId, restricted).stream()
                .collect(Collectors.groupingBy(HqBoardMember::getBoardId, Collectors.summingInt(m -> 1)));
    }

    private static HqStageResponse toStage(HqStage s) {
        return new HqStageResponse(s.getId(), s.getName(), s.getSortOrder());
    }

    private static HqFolderResponse toFolder(HqFolder f, int boardCount, Caller caller) {
        return new HqFolderResponse(f.getId(), f.getName(), boardCount, caller.mayEdit(f.getCreatedById()));
    }
}
