package xyz.hustlytasker.review.billing;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.ProfileStorageUsagePort;
import xyz.hustlytasker.review.repository.TaskProjectFileRepository;

import java.util.Collection;

/** V61 — backed-up project files are on R2 like review media and HQ files, so they count towards plan storage too. */
@Component
@RequiredArgsConstructor
public class TaskProjectFileStorageUsageAdapter implements ProfileStorageUsagePort {

    private final TaskProjectFileRepository fileRepository;

    @Override
    public long liveBytes(Collection<String> profileIds) {
        return profileIds.isEmpty() ? 0 : fileRepository.sumReadyBytesByProfileIdIn(profileIds);
    }
}
