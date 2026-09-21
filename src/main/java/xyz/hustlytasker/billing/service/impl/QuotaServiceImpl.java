package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.dto.response.UsageResponse;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.InvoiceUsagePort;
import xyz.hustlytasker.billing.service.PortalClientUsagePort;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.billing.service.StorageUsagePort;
import xyz.hustlytasker.billing.service.ProfileStorageUsagePort;
import org.springframework.beans.factory.ObjectProvider;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class QuotaServiceImpl implements QuotaService {

    private static final Set<ProfileRole> SEAT_ROLES = Set.of(ProfileRole.OWNER, ProfileRole.ADMIN, ProfileRole.USER);

    private final EntitlementsService entitlementsService;
    private final PlanSubscriptionMemberRepository memberRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceRepository workspaceRepository;
    private final StorageUsagePort storageUsagePort;
    /** Zero or more (HQ files today); an empty stream when no module stores per agency. */
    private final ObjectProvider<ProfileStorageUsagePort> profileStorageUsagePorts;
    private final InvoiceUsagePort invoiceUsagePort;
    private final PortalClientUsagePort portalClientUsagePort;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public void assertCanAddSeat(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        if (!ent.enforced() || ent.seatLimit() == null) {
            return;
        }
        if (seatsUsed(poolProfileIds(profileId)) + 1 > ent.seatLimit()) {
            throw new AppException(ErrorCode.BILLING_SEAT_CAP_EXCEEDED);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void assertSeatsWithinLimit(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        if (!ent.enforced() || ent.seatLimit() == null) {
            return;
        }
        if (seatsUsed(poolProfileIds(profileId)) > ent.seatLimit()) {
            throw new AppException(ErrorCode.BILLING_SEAT_CAP_EXCEEDED);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void assertCanStore(String profileId, long incomingBytes) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        if (!ent.enforced() || ent.storageLimitBytes() == null) {
            return;
        }
        long used = storedBytes(poolProfileIds(profileId));
        if (used + Math.max(0, incomingBytes) > ent.storageLimitBytes()) {
            throw new AppException(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void assertCanIssueInvoice(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        if (!ent.enforced() || ent.invoicesPerMonth() == null) {
            return;
        }
        if (invoicesThisMonth(poolProfileIds(profileId)) + 1 > ent.invoicesPerMonth()) {
            throw new AppException(ErrorCode.BILLING_INVOICE_QUOTA_EXCEEDED);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void assertCanAddPortalClient(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        if (!ent.enforced() || ent.portalClients() == null) {
            return;
        }
        if (portalClientUsagePort.countActivePortalClients(poolProfileIds(profileId)) + 1 > ent.portalClients()) {
            throw new AppException(ErrorCode.BILLING_PORTAL_CLIENT_QUOTA_EXCEEDED);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public UsageResponse getUsage(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        List<String> pool = poolProfileIds(profileId);
        List<String> workspaces = workspaceIds(pool);
        return new UsageResponse(
                seatsUsed(pool), ent.seatLimit(),
                storedBytes(pool, workspaces), ent.storageLimitBytes(),
                invoicesThisMonth(pool), ent.invoicesPerMonth(),
                portalClientUsagePort.countActivePortalClients(pool), ent.portalClients(),
                pool.size(), ent.profilesIncluded(),
                ent.enforced());
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private long storedBytes(List<String> pool) {
        return storedBytes(pool, workspaceIds(pool));
    }

    /** Workspace bytes (review media) plus agency-level bytes (HQ files) — one number for the plan's storage cap. */
    private long storedBytes(List<String> pool, List<String> workspaces) {
        return storageUsagePort.liveBytes(workspaces)
                + profileStorageUsagePorts.orderedStream().mapToLong(port -> port.liveBytes(pool)).sum();
    }

    /** Mọi profile chung gói với {@code profileId} (gồm chính nó); không có gói ⇒ chỉ chính nó. */
    private List<String> poolProfileIds(String profileId) {
        return memberRepository.findByProfileId(profileId)
                .map(m -> memberRepository.findBySubscriptionIdOrderByAddedAtAsc(m.getSubscriptionId())
                        .stream().map(PlanSubscriptionMember::getProfileId).toList())
                .orElse(List.of(profileId));
    }

    /**
     * AF A1.5 (D-AF-3, OPEN_ITEMS N43 (2)): MỌI workspace chưa xoá cứng — ACTIVE, SUSPENDED (profile trong thùng rác) và
     * SOFT_DELETED. Chỉ đếm ACTIVE là lỗ lách: bỏ workspace vào thùng rác ⇒ toàn bộ byte/hoá đơn của nó "biến mất" khỏi usage,
     * upload/lập hoá đơn tiếp ở workspace khác, rồi khôi phục ({@code restoreWorkspace}/{@code restoreProfile} không qua cổng
     * quota). Byte trong thùng rác vẫn nằm trên R2 thật và hoá đơn đã phát hành vẫn là hoá đơn của tháng đó.
     */
    private List<String> workspaceIds(List<String> profileIds) {
        return profileIds.isEmpty() ? List.of()
                : workspaceRepository.findByProfileIdIn(profileIds).stream().map(Workspace::getId).toList();
    }

    /** Ghế = User duy nhất trên mọi profile trong pool, trừ role CLIENT (§2.4-A.5). */
    private long seatsUsed(List<String> profileIds) {
        Set<String> users = new HashSet<>();
        for (String pid : profileIds) {
            for (ProfileAccess pa : profileAccessRepository.findByProfileIdAndRoleIn(pid, SEAT_ROLES)) {
                users.add(pa.getUserId());
            }
        }
        return users.size();
    }

    private long invoicesThisMonth(List<String> profileIds) {
        LocalDate first = LocalDate.now(clock).withDayOfMonth(1);
        LocalDateTime from = first.atStartOfDay();
        LocalDateTime to = first.plusMonths(1).atStartOfDay();
        List<String> workspaces = workspaceIds(profileIds);
        return workspaces.isEmpty() ? 0 : invoiceUsagePort.countIssuedBetween(workspaces, from, to);
    }
}
