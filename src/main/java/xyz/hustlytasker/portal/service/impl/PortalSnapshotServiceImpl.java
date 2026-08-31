package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.service.PortalInvoiceService;
import xyz.hustlytasker.portal.service.PortalSnapshotService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalDerive;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;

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

    @Override
    public PortalSnapshotResponse build(ShareLinkScope scope) {
        // Phạm vi rỗng thì không gọi DB: `IN ()` là JPQL không hợp lệ ở một số provider, và một link
        // không với tới workspace nào là chuyện có thật (profile chưa có workspace ACTIVE nào).
        if (scope.workspaceIds().isEmpty() || scope.clientIds().isEmpty()) {
            return PortalSnapshotResponse.builder().tasks(List.of()).invoices(List.of()).build();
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

        return PortalSnapshotResponse.builder()
                .tasks(tasks.stream()
                        // State diagram: task đã huỷ chỉ hiện tombstone nếu khách TỪNG hành động.
                        .filter(t -> PortalDerive.isVisibleToClient(t.getClientReview(), Boolean.TRUE.equals(t.getIsArchived())))
                        .map(this::toPortalTask)
                        .toList())
                .invoices(invoices.stream()
                        .map(i -> invoiceService.toPortalInvoice(i, itemsByInvoice.getOrDefault(i.id(), List.of())))
                        .toList())
                .build();
    }

    private PortalSnapshotResponse.PortalTask toPortalTask(Task t) {
        boolean archived = Boolean.TRUE.equals(t.getIsArchived());
        return PortalSnapshotResponse.PortalTask.builder()
                .id(t.getId())
                .title(t.getTitle())
                .status(PortalDerive.deriveClientStatus(t.getStatus(), t.getClientReview(), archived))
                .needsYourAction(PortalDerive.needsClientAction(t.getStatus(), t.getClientReview(), archived))
                .deadline(t.getDeadline())
                .productLink(t.getProductLink())
                .clientFeedback(t.getClientFeedback())
                .clientReviewedAt(t.getClientReviewedAt())
                .workspaceId(t.getWorkspaceId())
                .clientId(t.getClientId())
                .build();
    }

}
