package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Trả về từ C2 ({@code approve-send}, #33) và C3 ({@code confirm-fix}, #43). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskStatusFlipResponse {

    private String taskId;
    private String status;
    private String clientReview;
    private String productLink;
    private Integer version;
}
