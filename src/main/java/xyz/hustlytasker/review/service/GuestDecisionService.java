package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.SubmitGuestDecisionRequest;
import xyz.hustlytasker.review.dto.response.GuestDecisionResponse;

/**
 * F08 C3-C9 — {@code ShareDecisionService.submitGuestDecision} của class diagram, cụm 3 của sequence
 * (msg#28-60). Lõi của cả F08.
 *
 * <p><b>Bốn bất biến của cụm này, chép lại từ §3 checklist vì cả bốn đều dễ mất khi refactor:</b>
 * <ol>
 *   <li><b>msg#46 — bấm lại đúng quyết định đang có là 200 no-op, và ghi chú VẪN được lưu.</b> An
 *       toàn khi double-click là yêu cầu, không phải may mắn. Spec v2 AC11: một "Request changes" lặp lại trên bản
 *       mới nhất KÈM ghi chú mới vẫn là góp ý thật — task đi theo V5 từ chỗ nó đang đứng (A6 đứng yên) và editor +
 *       quản lý được báo; không kèm ghi chú thì không có gì xảy ra.</li>
 *   <li><b>msg#58 — phát sự kiện thất bại KHÔNG làm hỏng request.</b> Khách vẫn nhận 200 vì cú lật
 *       đã commit.</li>
 *   <li><b>{@code opt [isHead]} — chỉ quyết định trên bản MỚI NHẤT mới lan ra ngoài.</b> Quyết định
 *       trên một bản cũ (chỉ thấy được khi {@code showAllVersions=true}) lật đúng state của chính
 *       nó, không đụng {@code ReviewAsset.statusId} và không đụng Task.</li>
 *   <li><b>§4 luật 4 — "mới nhất thắng", và MỖI cú lật ghi một dòng {@code ReviewActivity}.</b> Lịch
 *       sử nằm ở nhật ký hoạt động, không nằm trong trạng thái; khách được đổi ý bao nhiêu lần tuỳ ý.</li>
 * </ol>
 */
public interface GuestDecisionService {

    GuestDecisionResponse submit(String slug,
                                 String unlockToken,
                                 String guestToken,
                                 SubmitGuestDecisionRequest request,
                                 String userAgent);
}
