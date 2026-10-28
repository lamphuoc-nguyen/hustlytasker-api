package xyz.hustlytasker.task.resource;

/** Storage owns blobs and library authorization. Task owns only stable references, never object-store credentials. */
public interface ResourceFileLookup {
    record FileInfo(String id, String fileName, long sizeBytes, String contentType) {}
    record LibraryInfo(String label, String url) {}
    FileInfo requireAttachable(String caller, String workspaceId, String taskId, String fileId);
    FileInfo fileInfo(String workspaceId, String fileId);
    LibraryInfo library(String caller, String workspaceId, String kind, String targetId);
}
