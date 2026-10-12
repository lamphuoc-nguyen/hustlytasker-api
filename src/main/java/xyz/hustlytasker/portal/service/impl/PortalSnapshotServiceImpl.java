package xyz.hustlytasker.portal.service.impl;

import xyz.hustlytasker.review.portal.ClientDeliverableQuery;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.portal.util.PortalTaskStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.service.PortalInvoiceService;
import xyz.hustlytasker.portal.service.PortalSnapshotService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalDerive;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.PortalAppearance;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * msg#8–13 — dựng snapshot cho trang portal.
 *
 * <p><b>Chưa có msg#10</b> ({@code reviewAsset.findMany (READY) + findClientReviewSlugs}): module
 * {@code review} hiện không expose {@code NamedInterface} nào nên {@code portal} không thể phụ thuộc vào
 * nó. Mở ranh giới đó là một thay đổi có chủ đích, làm riêng một lượt. Trong lúc chờ, {@code productLink}
 * của Task vẫn dẫn khách sang {@code /r/{slug}} — F07 đã ghi sẵn giá trị đó khi duyệt-và-gửi-khách, nên
 * đường xem video KHÔNG bị chặn; thứ còn thiếu là danh sách asset kèm trạng thái READY.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalSnapshotServiceImpl implements PortalSnapshotService {

    private final TaskRepository taskRepository;
    // F14 D1: Invoice/InvoiceItem thật đã dời sang module finance — đọc qua cổng InvoicePortalQuery
    // (finance implement) thay vì InvoiceRepository/InvoiceItemRepository trực tiếp.
    private final InvoicePortalQuery invoicePortalQuery;
    // Mapping hoá đơn sống ở MỘT chỗ: danh sách (msg#9) và PDF (msg#52) phải whitelist y hệt
    // nhau. Hai bản sao là một cửa rò chờ sẵn — chỉ cần sửa một bên là bên kia lệch.
    private final PortalInvoiceService invoiceService;
    private final WorkspaceRepository workspaceRepository;
    private final ClientRepository clientRepository;
    private final ClientDeliverableQuery clientDeliverableQuery;
    private final ProfileRepository profileRepository;
    private final AgencyBrandService agencyBrandService;

    @Override
    public PortalSnapshotResponse build(ShareLinkScope scope) {
        // The new-request wizard's two pickers. Sent even when there are no tasks/invoices yet — a brand-new
        // client with nothing shared is exactly who needs to file their first request.
        List<PortalSnapshotResponse.PortalPeriod> periods = toPeriods(scope);
        List<PortalSnapshotResponse.PortalBrand> brands = toBrands(scope);
        PortalSnapshotResponse.PortalAppearanceView appearance = toAppearance(scope.profileId());
        PortalSnapshotResponse.PortalAccessView access =
                new PortalSnapshotResponse.PortalAccessView(scope.allowVideoComments(), scope.canApprove());

        // Phạm vi rỗng thì không gọi DB: `IN ()` là JPQL không hợp lệ ở một số provider, và một link
        // không với tới workspace nào là chuyện có thật (profile chưa có workspace ACTIVE nào).
        if (scope.workspaceIds().isEmpty() || scope.clientIds().isEmpty()) {
            return PortalSnapshotResponse.builder()
                    .tasks(List.of())
                    .invoices(List.of())
                    .periods(periods)
                    .brands(brands)
                    .appearance(appearance)
                    .access(access)
                    .build();
        }

        List<Task> tasks = taskRepository.findPortalTasksByWorkspaceIdIn(scope.workspaceIds(), scope.clientIds());
        List<InvoicePortalQuery.InvoiceView> invoices = invoicePortalQuery.findPortalInvoicesByWorkspaceIdIn(
                scope.workspaceIds(), scope.clientIds());

        // MỘT truy vấn cho toàn bộ dòng của mọi hoá đơn, rồi gom trong bộ nhớ — không phải một truy vấn
        // mỗi hoá đơn. Đây là endpoint khách mở đầu tiên và mở nhiều nhất; N+1 ở đây là N+1 ở chỗ tệ nhất.
        Map<String, List<InvoicePortalQuery.InvoiceItemView>> itemsByInvoice = invoices.isEmpty()
                ? Map.of()
                : invoicePortalQuery.findItemsByInvoiceIdIn(invoices.stream()
                                .map(InvoicePortalQuery.InvoiceView::id).toList())
                        .stream()
                        .collect(Collectors.groupingBy(InvoicePortalQuery.InvoiceItemView::invoiceId));

        List<Task> visible = tasks.stream()
                // State diagram: task đã huỷ chỉ hiện tombstone nếu khách TỪNG hành động.
                .filter(t -> PortalDerive.isVisibleToClient(t.getClientReview(), Boolean.TRUE.equals(t.getIsArchived())))
                .toList();
        // Media only for work the client has been sent: an IN_PROGRESS task's cut is still internal.
        Map<String, ClientDeliverableQuery.DeliverablePreview> previews = clientDeliverableQuery.previews(
                scope.workspaceIds(),
                visible.stream().filter(t -> clientStatus(t) != PortalTaskStatus.IN_PROGRESS).map(Task::getId).toList());

        return PortalSnapshotResponse.builder()
                .tasks(visible.stream().map(t -> toPortalTask(t, previews.get(t.getId()))).toList())
                .invoices(invoices.stream()
                        .map(i -> invoiceService.toPortalInvoice(i, itemsByInvoice.getOrDefault(i.id(), List.of())))
                        .toList())
                .periods(periods)
                .brands(brands)
                .appearance(appearance)
                .access(access)
                .build();
    }

    /**
     * msg#39 "period" picker — the scope's ACTIVE workspaces, newest first. Filtered through
     * {@code scope.coversWorkspace} rather than re-deriving the set, so the list can never offer a workspace
     * that {@code ClientTaskRequestService#submit} would then reject as out of scope.
     */
    private List<PortalSnapshotResponse.PortalPeriod> toPeriods(ShareLinkScope scope) {
        if (scope.workspaceIds().isEmpty()) {
            return List.of();
        }
        return workspaceRepository
                .findByProfileIdAndStatusOrderByCreatedAtDesc(scope.profileId(), WorkspaceStatus.ACTIVE)
                .stream()
                .filter(w -> scope.coversWorkspace(w.getId()))
                .map(w -> PortalSnapshotResponse.PortalPeriod.builder().id(w.getId()).name(w.getName()).build())
                .toList();
    }

    /**
     * msg#39 "brand" picker — the link's own client first, then its sub-clients in CRM order. The root is
     * always sent with {@code parentId = null} (even when the link was issued to a sub-client), since the
     * scope is only ever one level deep and the portal treats a null parent as "the link's own client".
     */
    private List<PortalSnapshotResponse.PortalBrand> toBrands(ShareLinkScope scope) {
        if (scope.clientIds().isEmpty()) {
            return List.of();
        }
        Integer rootId = scope.rootClientId();
        return clientRepository.findAllById(scope.clientIds()).stream()
                .sorted(Comparator.comparing((Client c) -> !c.getId().equals(rootId))
                        .thenComparing(Client::getSortOrder)
                        .thenComparing(Client::getId))
                .map(c -> PortalSnapshotResponse.PortalBrand.builder()
                        .id(c.getId())
                        .name(c.getName())
                        .parentId(c.getId().equals(rootId) ? null : rootId)
                        .acceptsRequests(Boolean.TRUE.equals(c.getAcceptsRequests()))
                        .build())
                .toList();
    }

    /** The agency's portal look (defaults when it set nothing, or the profile row is somehow gone). */
    private PortalSnapshotResponse.PortalAppearanceView toAppearance(String profileId) {
        Profile profile = profileRepository.findById(profileId).orElse(null);
        PortalAppearance a = PortalAppearance.read(profile == null ? null : profile.getSettings());
        return PortalSnapshotResponse.PortalAppearanceView.builder()
                .agencyName(profile == null ? null : profile.getName())
                .logoUrl(profile == null ? null : profile.getLogoUrl())
                .accent(a.accent())
                .theme(a.theme().name())
                .showProjectHeader(a.showProjectHeader())
                .headerCollapsed(a.headerCollapsed())
                .showAgencyBranding(a.showAgencyBranding())
                // OC F1 (BG6): cùng luật gate WHITE_LABEL với thư gửi khách (AgencyBrandService, D-OC-2).
                .hideProductMark(profile != null && agencyBrandService.forProfile(profileId).whiteLabel())
                .build();
    }

    private static PortalTaskStatus clientStatus(Task t) {
        return PortalDerive.deriveClientStatus(t.getStatus(), t.getClientReview(), Boolean.TRUE.equals(t.getIsArchived()));
    }

    /**
     * Spec v2 R5 / §9.4: the delivery link is the client's only when it was delivered — never for work still in progress
     * (the same gate as the media previews), and never the editor's own "submit by link" (V69: their internal submission,
     * which the send replaces with the review link) unless an admin closed the task with it (Hoàn tất is the admin's
     * approval). Before, the portal calendar opened an editor's raw link before anyone had approved or sent it.
     */
    private static String deliveryLinkForClient(Task t) {
        if (clientStatus(t) == PortalTaskStatus.IN_PROGRESS) {
            return null;
        }
        if (t.getProductLinkSource() == ProductLinkSource.EDITOR && !TaskStatusCatalog.COMPLETED.equals(t.getStatus())) {
            return null;
        }
        return t.getProductLink();
    }

    private PortalSnapshotResponse.PortalTask toPortalTask(Task t, ClientDeliverableQuery.DeliverablePreview preview) {
        boolean archived = Boolean.TRUE.equals(t.getIsArchived());
        return PortalSnapshotResponse.PortalTask.builder()
                .id(t.getId())
                .title(t.getTitle())
                .status(clientStatus(t))
                .needsYourAction(PortalDerive.needsClientAction(t.getStatus(), t.getClientReview(), archived))
                .deadline(t.getDeadline())
                .productLink(deliveryLinkForClient(t))
                .clientFeedback(t.getClientFeedback())
                .clientReviewedAt(t.getClientReviewedAt())
                .workspaceId(t.getWorkspaceId())
                .clientId(t.getClientId())
                .deliverable(preview == null ? null : PortalSnapshotResponse.PortalDeliverable.builder()
                        .versionNumber(preview.versionNumber())
                        .sizeBytes(preview.sizeBytes())
                        .mediaKind(preview.mediaKind())
                        .durationMs(preview.durationMs())
                        .uploadedAt(preview.uploadedAt())
                        .playbackId(preview.playbackId())
                        .thumbnailToken(preview.thumbnailToken())
                        .build())
                .build();
    }

}
