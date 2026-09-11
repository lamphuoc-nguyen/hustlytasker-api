package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** RV D4 — kết quả {@code DELETE comments/{id}}: số comment (gốc + reply) vừa bị xoá mềm trong lượt này. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentDeleteResponse {

    private String id;
    private int removed;
}
