package xyz.hustlytasker.review.billing;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.StorageUsagePort;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;

import java.util.Collection;
import xyz.hustlytasker.review.repository.CommentAttachmentRepository;

/** F17 E — {@code review} là chủ {@code ReviewVersion}, nên nó đếm; billing chỉ hỏi. BG2 đóng bằng đúng một câu SUM. */
@Component
@RequiredArgsConstructor
public class ReviewStorageUsageAdapter implements StorageUsagePort {

    private final ReviewVersionRepository versionRepository;
    private final CommentAttachmentRepository attachmentRepository;

    /** AF A1.8 (N29 = (a)): + byte ảnh đính kèm comment — chúng cũng nằm trên R2 và trước đó không ai đếm. */
    @Override
    public long liveBytes(Collection<String> workspaceIds) {
        return workspaceIds.isEmpty() ? 0
                : versionRepository.sumLiveBytesByWorkspaceIds(workspaceIds) + attachmentRepository.sumBytesByWorkspaceIds(workspaceIds);
    }
}
