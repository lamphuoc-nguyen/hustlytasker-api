package xyz.hustlytasker.portal.billing;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.PortalClientUsagePort;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;

import java.util.Collection;

/** F17 E — "khách portal" = khách có ít nhất một ClientShareLink chưa thu hồi; {@code portal} là chủ bảng đó. */
@Component
@RequiredArgsConstructor
public class PortalClientUsageAdapter implements PortalClientUsagePort {

    private final ClientShareLinkRepository shareLinkRepository;

    @Override
    public long countActivePortalClients(Collection<String> profileIds) {
        return profileIds.isEmpty() ? 0 : shareLinkRepository.countActivePortalClients(profileIds);
    }
}
