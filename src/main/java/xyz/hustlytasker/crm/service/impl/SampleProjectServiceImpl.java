package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.response.SampleProjectResponse;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.crm.service.SampleProjectService;
import xyz.hustlytasker.task.service.SampleTaskService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SampleProjectServiceImpl implements SampleProjectService {

    private static final String ACTIVE_STATUS = "ACTIVE";
    static final String BRAND_NAME = "Northstar Studio";
    static final String PROJECT_NAME = "September campaign";
    static final String PROJECT_BRIEF = """
            <p><strong>Campaign goals:</strong> launch the autumn collection and fill the launch event.</p>
            <p><strong>Audience:</strong> 25–40, design-minded, on Instagram and YouTube.</p>
            <p><strong>Deliverables:</strong> a main video in three formats, two opening clips to test, a client \
            testimonial and the written brief.</p>
            <p><em>This is a sample project — explore it, then move the brand to Trash when you're done.</em></p>
            """;

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final ProfileAccessService profileAccessService;
    private final ProjectRepository projectRepository;
    private final ClientRepository clientRepository;
    private final ClientAdminService clientAdminService;
    private final ClientService clientService;
    private final SampleTaskService sampleTaskService;

    @Override
    @Transactional
    public SampleProjectResponse createSample(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        String profileId = workspace.getProfileId();
        if (profileId == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // Two clicks at once must not make two examples.
        projectRepository.acquireAdvisoryLock("crm:sample:" + profileId);

        List<Client> roots = clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profileId, ACTIVE_STATUS);
        for (Client root : roots) {
            if (Boolean.TRUE.equals(root.getIsSample())) {
                Integer projectId = clientRepository.findByProfileIdAndParentIdAndStatus(profileId, root.getId(), ACTIVE_STATUS)
                        .stream().min(Comparator.comparing(Client::getId)).map(Client::getId).orElse(null);
                return new SampleProjectResponse(root.getId(), projectId, false);
            }
        }

        // The agency may already have a real "Northstar Studio"; the example never takes its name. Checked here first —
        // ClientService.createClient refusing a duplicate would roll the whole transaction back.
        Set<String> taken = roots.stream().map(c -> normalize(c.getName())).collect(Collectors.toSet());
        String brandName = taken.contains(normalize(BRAND_NAME)) ? BRAND_NAME + " (sample)" : BRAND_NAME;
        for (int n = 2; taken.contains(normalize(brandName)); n++) {
            brandName = BRAND_NAME + " (sample " + n + ")";
        }

        // Through the ordinary create path: the same access, plan and name rules as a brand made by hand.
        Integer brandId = clientService.createClient(callerUserId, workspaceId,
                CreateClientRequest.builder().name(brandName).build()).getId();
        clientAdminService.markSample(brandId);
        Integer projectId = clientService.createClient(callerUserId, workspaceId,
                CreateClientRequest.builder().name(PROJECT_NAME).parentId(brandId).build()).getId();
        clientService.setBrief(callerUserId, workspaceId, projectId,
                xyz.hustlytasker.crm.dto.request.SetClientBriefRequest.builder().brief(PROJECT_BRIEF).baseRevision(0L).build());
        sampleTaskService.seed(callerUserId, workspaceId, projectId);
        return new SampleProjectResponse(brandId, projectId, true);
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase();
    }
}
