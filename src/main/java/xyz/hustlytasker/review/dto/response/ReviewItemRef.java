package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;

/** Một mục trong {@code restored[]} / {@code movedToRoot[]} của msg#21 — đủ để UI hiển thị và điều hướng. */
@Builder
public record ReviewItemRef(ReviewTrashItemType type, String id, String name) {
}
