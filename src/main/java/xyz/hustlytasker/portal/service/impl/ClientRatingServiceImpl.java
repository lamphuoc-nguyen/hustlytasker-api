package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.dto.request.SubmitRatingRequest;
import xyz.hustlytasker.portal.entity.Rating;
import xyz.hustlytasker.portal.repository.RatingRepository;
import xyz.hustlytasker.portal.service.ClientRatingService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.portal.util.PortalScopedTaskResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.portal.util.PortalDerive;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * F09 D2. Xem javadoc {@link ClientRatingService}.
 */
@Service
@RequiredArgsConstructor
public class ClientRatingServiceImpl implements ClientRatingService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final PortalScopedTaskResolver taskResolver;
    private final RatingRepository ratingRepository;
    private final Clock clock;

    @Override
    @Transactional
    public void submitRating(ShareLinkScope scope, String taskId, SubmitRatingRequest request) {
        Task task = taskResolver.resolve(scope, taskId);

        boolean archived = Boolean.TRUE.equals(task.getIsArchived());
        boolean approved = !archived
                && (TaskStatusCatalog.COMPLETED.equals(task.getStatus())
                    || PortalDerive.CLIENT_REVIEW_APPROVED.equals(task.getClientReview()));
        // Không có assignee thì không có ai để chấm — dữ liệu bất thường, đối xử như "chưa sẵn sàng".
        if (!approved || task.getAssigneeId() == null) {
            throw new AppException(ErrorCode.PORTAL_RATING_NOT_ELIGIBLE);
        }

        // Pre-check TRƯỚC insert — đường thường không phải để UNIQUE tự nổ. try/catch bên dưới là lớp
        // phòng thủ THỨ HAI cho race hai request cùng lúc (cùng khuôn F08-15).
        if (ratingRepository.existsByTaskId(task.getId())) {
            throw new AppException(ErrorCode.PORTAL_RATING_ALREADY_SUBMITTED);
        }

        try {
            ratingRepository.saveAndFlush(Rating.builder()
                    .taskId(task.getId())
                    .clientId(null) // chấm qua share link ⇒ không có User đăng nhập (javadoc Rating).
                    .staffId(task.getAssigneeId())
                    .creativeQuality(request.getCreativeQuality())
                    .responsiveness(request.getResponsiveness())
                    .communication(request.getCommunication())
                    .qualitativeFeedback(PortalTextSanitizer.sanitizeClientText(request.getQualitativeFeedback()))
                    .createdAt(LocalDateTime.now(clock))
                    .workspaceId(task.getWorkspaceId())
                    .ratedVia("SHARE_LINK")
                    .shareLinkId(scope.shareLinkId())
                    .build());
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.PORTAL_RATING_ALREADY_SUBMITTED);
        }

        AUDIT_LOG.info("event=PORTAL_TASK_RATED taskId={} shareLinkId={}", task.getId(), scope.shareLinkId());
    }
}
