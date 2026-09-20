package xyz.hustlytasker.hq.dto.response;

import java.util.List;

/** Everything the Headquarters page shows: folders (by name) and boards (most recently updated first). */
public record HqOverviewResponse(List<HqFolderResponse> folders, List<HqBoardResponse> boards) {
}
