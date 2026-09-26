package xyz.hustlytasker.hq.service;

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

/**
 * Velox HQ — the agency's internal boards. Every call needs team access to the agency (ProfileRole USER and up); a
 * client-role member, another agency's user or a guest gets the same generic denial as any other profile route. Ids of
 * another agency's boards/folders answer 404, like a missing one.
 */
public interface HqService {

    HqOverviewResponse overview(String callerUserId, String profileId);

    HqBoardResponse getBoard(String callerUserId, String profileId, String boardId);

    HqBoardResponse createBoard(String callerUserId, String profileId, CreateHqBoardRequest request);

    /** Creator or agency admin. */
    HqBoardResponse updateBoard(String callerUserId, String profileId, String boardId, UpdateHqBoardRequest request);

    /** Creator or agency admin. */
    void deleteBoard(String callerUserId, String profileId, String boardId);

    /** VX-R14 — who may open this board, plus the people the rule always lets in. Any teammate who may open it. */
    xyz.hustlytasker.hq.dto.response.HqBoardAccessResponse boardAccess(String callerUserId, String profileId,
                                                                      String boardId);

    /** VX-R14 — save the board's access whole. The board's creator or an agency admin. */
    xyz.hustlytasker.hq.dto.response.HqBoardAccessResponse setBoardAccess(
            String callerUserId, String profileId, String boardId,
            xyz.hustlytasker.hq.dto.request.SetHqBoardAccessRequest request);

    HqFolderResponse createFolder(String callerUserId, String profileId, HqFolderRequest request);

    /** Creator or agency admin. */
    HqFolderResponse renameFolder(String callerUserId, String profileId, String folderId, HqFolderRequest request);

    /** Creator or agency admin; its boards move out of the folder, never deleted. */
    void deleteFolder(String callerUserId, String profileId, String folderId);

    // ─── A board's contents (VX-D22). Items are the team's shared work: any member adds, edits and moves them; only
    // an item's creator (or an agency admin) deletes it. The board's stages are structure — board editors only.

    HqBoardContentResponse content(String callerUserId, String profileId, String boardId);

    HqStageResponse addStage(String callerUserId, String profileId, String boardId, HqStageRequest request);

    HqStageResponse renameStage(String callerUserId, String profileId, String stageId, HqStageRequest request);

    /** Its items move to the stage on its left (or right, for the first); the board's last stage can't be deleted. */
    void deleteStage(String callerUserId, String profileId, String stageId);

    HqItemResponse createItem(String callerUserId, String profileId, String boardId, CreateHqItemRequest request);

    HqItemResponse updateItem(String callerUserId, String profileId, String itemId, UpdateHqItemRequest request);

    /** Drag and drop: the stage it lands on and where in that stage. */
    HqItemResponse moveItem(String callerUserId, String profileId, String itemId, MoveHqItemRequest request);

    /** Item creator or agency admin. */
    void deleteItem(String callerUserId, String profileId, String itemId);
}
