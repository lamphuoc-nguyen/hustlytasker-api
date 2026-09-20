package xyz.hustlytasker.hq.dto.response;

/** An HQ folder; {@code canEdit}: the caller may rename or delete it (its creator, or an agency admin). */
public record HqFolderResponse(String id, String name, int boardCount, boolean canEdit) {
}
