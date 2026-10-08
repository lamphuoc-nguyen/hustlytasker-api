package xyz.hustlytasker.review.dto.response;

import java.util.List;

/** The finder's page: at most {@code limit} files; {@code truncated} when more matched (narrow the filters). */
public record StorageFileSearchResponse(List<StorageFileResponse> files, boolean truncated) {
}
