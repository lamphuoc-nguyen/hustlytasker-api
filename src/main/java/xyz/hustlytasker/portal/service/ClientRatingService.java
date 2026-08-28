package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.request.SubmitRatingRequest;

/**
 * F09 D2 {@code submitRatingViaToken}. State diagram: {@code Rated} chỉ reachable từ {@code Approved} —
 * khách chỉ chấm sao được thứ mình ĐÃ duyệt, không phải thứ vừa yêu cầu sửa. Một lần duy nhất mỗi task
 * ({@code Rating.taskId} UNIQUE) — guard nằm ở tầng service, không để UNIQUE tự nổ thành 500 (họ F08-15).
 */
public interface ClientRatingService {

    void submitRating(ShareLinkScope scope, String taskId, SubmitRatingRequest request);
}
