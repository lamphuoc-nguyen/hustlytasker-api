package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.SetAssetStatusRequest;
import xyz.hustlytasker.review.dto.response.AssetStatusResponse;
import xyz.hustlytasker.review.dto.response.StatusHistoryEntryResponse;

import java.util.List;

/** RV C3 + C7 — "StatusService" của class diagram F07 ({@code getReviewStatusOptions}, {@code setAssetStatus}) + lịch sử. */
public interface ReviewAssetStatusService {

    /** Các status Task gắn được lên asset, theo thứ tự khai báo của {@code TaskStatusCatalog}. */
    List<String> listStatusOptions();

    /** Mọi thành viên workspace; {@code statusId} là một status Task hợp lệ hoặc null ("bỏ trạng thái"). */
    AssetStatusResponse setAssetStatus(String callerUserId, String assetId, SetAssetStatusRequest request);

    /** Activity trạng thái của asset ({@code ReviewActivityTypes.ASSET_STATUS_HISTORY_TYPES}), cũ nhất trước. */
    List<StatusHistoryEntryResponse> getStatusHistory(String callerUserId, String assetId);
}
