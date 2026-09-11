package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** RV D2/D5 — một emoji gộp trên một comment: đếm và cờ "tôi đã bấm". */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentReactionResponse {

    private String emoji;
    private int count;
    private boolean reactedByMe;
}
