package xyz.hustlytasker.client.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.BrandFolder;
import xyz.hustlytasker.client.repository.BrandFolderRepository;
import xyz.hustlytasker.client.service.BrandFolderAdminService;

/**
 * V57 — the only implementation of {@link BrandFolderAdminService}. Same boundary as {@link ClientAdminServiceImpl}:
 * access, the name rules and the folder count are checked by {@code crm.ClientService} before anything here runs.
 */
@Service
@RequiredArgsConstructor
public class BrandFolderAdminServiceImpl implements BrandFolderAdminService {

    private final BrandFolderRepository brandFolderRepository;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public BrandFolder create(String profileId, String name, String createdById) {
        // Appended: a new heading goes to the end of the list rather than jumping above what is already there.
        int next = brandFolderRepository.findByProfileIdOrderByPositionAscCreatedAtAsc(profileId).stream()
                .map(BrandFolder::getPosition)
                .reduce(-1, Math::max) + 1;
        return brandFolderRepository.save(BrandFolder.builder()
                .profileId(profileId)
                .name(name)
                .position(next)
                .createdById(createdById)
                .build());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void rename(String folderId, String name) {
        // Defensive orElseThrow, like renameClient — crm.ClientService just loaded this row by (id, profile).
        BrandFolder folder = brandFolderRepository.findById(folderId).orElseThrow();
        folder.setName(name);
        brandFolderRepository.save(folder);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void delete(String folderId) {
        brandFolderRepository.deleteById(folderId);
    }
}
