package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.request.SubmitClientRequestRequest;
import xyz.hustlytasker.portal.dto.response.PortalClientRequestResponse;
import xyz.hustlytasker.portal.dto.response.PortalRequestSummaryResponse;

import java.util.List;

/**
 * F09 D1 {@code submitClientRequestViaToken} (msg#34-44) — khách gửi yêu cầu công việc MỚI, không chạm vào
 * bất kỳ {@code Task} nào đang tồn tại. Ghi ra {@code ClientTaskRequest} (status {@code NEW}); biến nó
 * thành một {@code Task} thật là việc của <b>F10 · Client request inbox</b> (A12 backlogged
 * {@code createTaskViaToken} — xem checklist).
 */
public interface ClientTaskRequestService {

    PortalClientRequestResponse submit(ShareLinkScope scope, SubmitClientRequestRequest request);

    /**
     * Những yêu cầu khách đã gửi trong phạm vi link (profile + workspace ACTIVE + client/brand con), mới nhất trước, tối đa
     * 100 — để khách xem lại trạng thái NEW/REVIEWING/ACCEPTED/REJECTED thay vì gửi xong là mất dấu.
     */
    List<PortalRequestSummaryResponse> listRequests(ShareLinkScope scope);
}
