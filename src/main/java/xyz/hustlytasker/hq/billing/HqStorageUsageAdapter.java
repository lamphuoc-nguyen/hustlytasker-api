package xyz.hustlytasker.hq.billing;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.ProfileStorageUsagePort;
import xyz.hustlytasker.hq.repository.HqItemFileRepository;

import java.util.Collection;

/** HQ files are on R2 like review media, so they count towards the agency's plan storage too. */
@Component
@RequiredArgsConstructor
public class HqStorageUsageAdapter implements ProfileStorageUsagePort {

    private final HqItemFileRepository fileRepository;

    @Override
    public long liveBytes(Collection<String> profileIds) {
        return profileIds.isEmpty() ? 0 : fileRepository.sumReadyBytesByProfileIdIn(profileIds);
    }
}
