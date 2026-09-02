package xyz.hustlytasker.client.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F15 D1 — implementation duy nhất của {@link ClientAdminService}. Xem javadoc interface: guard/lock/
 * duplicate-check là việc của caller ({@code crm.CrmActions}), method này chỉ còn đúng một câu INSERT.
 *
 * <p>Giai đoạn G (D8-D10) thêm ba method ghi nữa, cùng ranh giới "cổng ghi thuần" — không guard nào ở đây
 * ngoài đúng những gì javadoc interface đã ghi.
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

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void softDeleteSubtree(List<Integer> clientIds, LocalDateTime deletedAt, LocalDateTime hardDeleteAfter) {
        if (clientIds.isEmpty()) {
            return;
        }
        List<Client> rows = clientRepository.findAllById(clientIds);
        for (Client c : rows) {
            c.setStatus("SOFT_DELETED");
            c.setDeletedAt(deletedAt);
            c.setHardDeleteAfter(hardDeleteAfter);
            c.setUpdatedAt(deletedAt);
        }
        clientRepository.saveAll(rows);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void restoreClient(Integer clientId) {
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setStatus("ACTIVE");
        client.setDeletedAt(null);
        client.setHardDeleteAfter(null);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void hardDeleteClient(Integer clientId) {
        // Không catch DataIntegrityViolationException ở đây — D10: caller (crm.ClientServiceImpl) là nơi
        // dịch nó sang CRM_CLIENT_HAS_INVOICE. flush() ép câu DELETE chạy NGAY tại đây (không đợi tới lúc
        // commit ngoài phạm vi method này), cùng lý do WorkspaceServiceImpl.restoreWorkspace dùng
        // saveAndFlush cho race tương tự.
        clientRepository.deleteById(clientId);
        clientRepository.flush();
    }
}
