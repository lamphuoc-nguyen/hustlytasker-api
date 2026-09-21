package xyz.hustlytasker.hq.service;

import xyz.hustlytasker.hq.dto.request.HqCommentRequest;
import xyz.hustlytasker.hq.dto.request.InitiateHqFileRequest;
import xyz.hustlytasker.hq.dto.request.SaveHqDocumentRequest;
import xyz.hustlytasker.hq.dto.response.HqActivityResponse;
import xyz.hustlytasker.hq.dto.response.HqAnnounceResponse;
import xyz.hustlytasker.hq.dto.response.HqBoardFileResponse;
import xyz.hustlytasker.hq.dto.response.HqCommentResponse;
import xyz.hustlytasker.hq.dto.response.HqDocumentSavedResponse;
import xyz.hustlytasker.hq.dto.response.HqFileResponse;
import xyz.hustlytasker.hq.dto.response.HqFileUploadResponse;
import xyz.hustlytasker.hq.dto.response.HqItemDetailResponse;

import java.util.List;

/**
 * The HQ item page (VX-D23): document, comments, files and history of one item. Same scope and access as the board —
 * team only, another agency's ids answer 404. Anyone on the team edits the document and comments; deleting a comment
 * or file is its author's (or an agency admin's). Saving never notifies anyone; {@link #announce} does.
 */
public interface HqItemService {

    HqItemDetailResponse detail(String callerUserId, String profileId, String itemId);

    /** Compare-and-set on {@code baseVersion}: a save based on a stale version is refused (1378), never merged. */
    HqDocumentSavedResponse saveDocument(String callerUserId, String profileId, String itemId, SaveHqDocumentRequest request);

    /**
     * "Notify team": tells the people involved — the assignee, the item's and board's creators, and anyone who
     * commented — that the document changed. Nothing unannounced ⇒ 1379.
     */
    HqAnnounceResponse announce(String callerUserId, String profileId, String itemId);

    List<HqCommentResponse> comments(String callerUserId, String profileId, String itemId);

    HqCommentResponse addComment(String callerUserId, String profileId, String itemId, HqCommentRequest request);

    void deleteComment(String callerUserId, String profileId, String commentId);

    /** Newest first, the last 100 lines. */
    List<HqActivityResponse> history(String callerUserId, String profileId, String itemId);

    List<HqFileResponse> files(String callerUserId, String profileId, String itemId);

    /** VX-E20 — every file on every item of a board, newest first, each with its item. */
    List<HqBoardFileResponse> boardFiles(String callerUserId, String profileId, String boardId);

    HqFileUploadResponse initiateFile(String callerUserId, String profileId, String itemId, InitiateHqFileRequest request);

    /** The browser finished its PUT: check the object is really there and list the file. */
    HqFileResponse completeFile(String callerUserId, String profileId, String fileId);

    /** A short-lived download link that saves under the file's own name. */
    String fileDownloadUrl(String callerUserId, String profileId, String fileId);

    void deleteFile(String callerUserId, String profileId, String fileId);
}
