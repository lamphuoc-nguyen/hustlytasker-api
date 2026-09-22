package xyz.hustlytasker.crm.service;

import org.springframework.web.multipart.MultipartFile;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.crm.dto.response.ClientResponse;

/**
 * VX-E01 — a brand's image and kind. Same gate as every client-tree write: workspace ADMIN, profile ADMIN, the plan's
 * write lock.
 */
public interface BrandService {

    /** Any client (brand or campaign). 512×512 WebP, 5 MB max — the agency logo's pipeline. */
    ClientResponse uploadLogo(String callerUserId, String workspaceId, Integer clientId, MultipartFile file);

    ClientResponse removeLogo(String callerUserId, String workspaceId, Integer clientId);

    /**
     * A brand only. Becoming INTERNAL is refused while any portal link of the brand (or its campaigns) is live — revoke
     * them first, so nobody outside keeps seeing an internal brand.
     */
    ClientResponse setBrandKind(String callerUserId, String workspaceId, Integer clientId, BrandKind kind);
}
