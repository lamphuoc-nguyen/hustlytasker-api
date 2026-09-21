package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * VX-E04 — a note on a Document task. {@code kind} COMMENT (default) or SUGGESTION. A top-level note quotes the text it
 * is about ({@code quote} plus up to 64 characters of context either side and the quote's offset in the plain text);
 * a SUGGESTION also carries the replacement ({@code suggestion}, may be empty = delete the quote). A reply sets
 * {@code parentId} and nothing else but {@code body}.
 */
public record DocumentCommentRequest(
        String kind,
        String parentId,
        @PositiveOrZero Integer revision,
        @Size(max = 2_000, message = "Đoạn trích tối đa 2.000 ký tự") String quote,
        @Size(max = 64) String quotePrefix,
        @Size(max = 64) String quoteSuffix,
        @PositiveOrZero Integer quoteStart,
        @Size(max = 5_000, message = "Đề xuất tối đa 5.000 ký tự") String suggestion,
        @Size(max = 5_000, message = "Góp ý tối đa 5.000 ký tự") String body
) {
}
