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
import java.util.Map;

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
    public void restoreSubtree(List<Integer> clientIds) {
        if (clientIds.isEmpty()) {
            return;
        }
        // Đối xứng với softDeleteSubtree ngay trên: một mốc `now` dùng chung cho cả lô, không phải
        // LocalDateTime.now() gọi lại trong vòng lặp — mọi hàng của cùng một lượt khôi phục phải mang
        // cùng một `updatedAt`, đúng như mọi hàng của cùng một lượt xoá mang cùng `deletedAt`.
        LocalDateTime now = LocalDateTime.now();
        List<Client> rows = clientRepository.findAllById(clientIds);
        for (Client c : rows) {
            c.setStatus("ACTIVE");
            c.setDeletedAt(null);
            c.setHardDeleteAfter(null);
            c.setUpdatedAt(now);
        }
        clientRepository.saveAll(rows);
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

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void moveClient(Integer clientId, Integer newParentId) {
        // crm.ClientService đã kiểm client tồn tại ngay trước khi gọi — orElseThrow() ở đây chỉ là hàng
        // rào phòng thủ, không phải guard nghiệp vụ (đúng ranh giới "cổng ghi thuần").
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setParentId(newParentId);
        // V29/V57: only root clients carry a sidebar folder — becoming a sub-client drops it, so it can't
        // resurface later if the campaign is ever promoted back to a brand.
        if (newParentId != null) {
            client.setBrandFolderId(null);
        }
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setTimeline(Integer clientId, java.time.LocalDate startDate, java.time.LocalDate endDate) {
        // Same defensive orElseThrow() as renameClient — crm.ClientService already checked existence and the range.
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setStartDate(startDate);
        client.setEndDate(endDate);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setProjectStage(Integer clientId, String stage) {
        // crm.ClientService already checked existence and the stage's value.
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setProjectStage(stage);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void renameClient(Integer clientId, String newName) {
        // crm.ClientService đã kiểm client tồn tại ngay trước khi gọi — orElseThrow() ở đây chỉ là hàng
        // rào phòng thủ, không phải guard nghiệp vụ (đúng ranh giới "cổng ghi thuần").
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setName(newName);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setAcceptsRequests(Integer clientId, boolean acceptsRequests) {
        // Same defensive orElseThrow() as renameClient — crm.ClientService already checked existence.
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setAcceptsRequests(acceptsRequests);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setRequireLinkPassword(Integer clientId, boolean required) {
        // Same defensive orElseThrow() as renameClient — crm.ClientService already checked existence.
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setRequireLinkPassword(required);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setBrandFolder(Integer clientId, String brandFolderId) {
        // Same defensive orElseThrow() as renameClient — crm.ClientService already checked existence.
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setBrandFolderId(brandFolderId);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setBrief(Integer clientId, String brief, String updatedById) {
        // Same defensive orElseThrow() as renameClient — crm.ClientService already checked existence.
        Client client = clientRepository.findById(clientId).orElseThrow();
        LocalDateTime now = LocalDateTime.now();
        client.setBrief(brief);
        client.setBriefUpdatedAt(now);
        client.setBriefUpdatedById(updatedById);
        client.setUpdatedAt(now);
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void updateSortOrders(Map<Integer, Integer> sortOrderByClientId) {
        if (sortOrderByClientId.isEmpty()) {
            return;
        }
        // Một mốc `now` dùng chung cho cả lô — cùng lý do softDeleteSubtree/restoreSubtree tính now() một
        // lần: mọi hàng của cùng một lượt sắp xếp lại phải mang cùng một updatedAt.
        LocalDateTime now = LocalDateTime.now();
        List<Client> rows = clientRepository.findAllById(sortOrderByClientId.keySet());
        for (Client c : rows) {
            c.setSortOrder(sortOrderByClientId.get(c.getId()));
            c.setUpdatedAt(now);
        }
        clientRepository.saveAll(rows);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setBrandKind(Integer clientId, xyz.hustlytasker.client.entity.BrandKind kind) {
        // Same defensive orElseThrow() as renameClient — crm already checked existence.
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setBrandKind(kind);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void setLogoUrl(Integer clientId, String logoUrl) {
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setLogoUrl(logoUrl);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void markSample(Integer clientId) {
        Client client = clientRepository.findById(clientId).orElseThrow();
        client.setIsSample(true);
        client.setUpdatedAt(LocalDateTime.now());
        clientRepository.save(client);
    }
}
