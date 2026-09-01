package xyz.hustlytasker.client.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;

import java.time.LocalDateTime;

/**
 * F15 D1 — implementation duy nhất của {@link ClientAdminService}. Xem javadoc interface: guard/lock/
 * duplicate-check là việc của caller ({@code crm.CrmActions}), method này chỉ còn đúng một câu INSERT.
 */
@Service
@RequiredArgsConstructor
public class ClientAdminServiceImpl implements ClientAdminService {

    private final ClientRepository clientRepository;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public Client createClient(String name, Integer parentId, String profileId) {
        // updatedAt KHÔNG có DEFAULT ở DB (khác createdAt) — phải set tường minh, xem javadoc Client.updatedAt.
        Client client = Client.builder()
                .name(name)
                .parentId(parentId)
                .profileId(profileId)
                .status("ACTIVE")
                .updatedAt(LocalDateTime.now())
                .build();
        return clientRepository.save(client);
    }
}
