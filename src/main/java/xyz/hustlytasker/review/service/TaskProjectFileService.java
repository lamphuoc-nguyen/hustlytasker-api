package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.InitiateTaskProjectFileRequest;
import xyz.hustlytasker.review.dto.request.SaveTaskHandoffRequest;
import xyz.hustlytasker.review.dto.response.TaskProjectFileUploadResponse;
import xyz.hustlytasker.review.dto.response.TaskProjectFilesResponse;

import java.io.OutputStream;

/**
 * V61 — the task view's "Project file" tab (Timeliner parity): back up the editing project so anyone on the team can
 * pick the edit up, link the footage it needs, leave notes, and take it all away as one zip.
 *
 * <p>Team only: any workspace member who can open the task reads it; the task's admins and assignee change it. A file
 * goes browser → R2 on a presigned PUT like HQ files; its bytes count towards the plan's storage.
 */
public interface TaskProjectFileService {

    TaskProjectFilesResponse overview(String callerUserId, String taskId);

    TaskProjectFileUploadResponse initiate(String callerUserId, String taskId, InitiateTaskProjectFileRequest request);

    TaskProjectFilesResponse complete(String callerUserId, String taskId, String fileId);

    String downloadUrl(String callerUserId, String taskId, String fileId);

    TaskProjectFilesResponse delete(String callerUserId, String taskId, String fileId);

    TaskProjectFilesResponse saveHandoff(String callerUserId, String taskId, SaveTaskHandoffRequest request);

    /** Checks access and says what the zip will be called — before the first byte is written. */
    String packageFileName(String callerUserId, String taskId);

    /** The handoff package: the current project file (when it fits the cap) and a notes file with the links. */
    void writePackage(String callerUserId, String taskId, OutputStream out);
}
