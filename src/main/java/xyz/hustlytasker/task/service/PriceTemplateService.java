package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.CreatePriceTemplateRequest;
import xyz.hustlytasker.task.dto.response.PriceTemplateResponse;

import java.util.List;

/**
 * AF G4 (OPEN_ITEMS N48 (4), D-AF-34) — mẫu giá, port {@code price-template-actions.ts} hệ cũ: list (MEMBER+, non-admin không thấy
 * {@code priceUSD}), create (ADMIN+, trần 15/workspace giữ bằng advisory lock, 1353), delete (xoá cứng). Không có sửa (hệ cũ cũng
 * không). Cùng guard/gate/rate limit/audit ({@code price_template.*}) như {@link PricingRuleService}.
 */
public interface PriceTemplateService {

    int MAX_TEMPLATES_PER_WORKSPACE = 15;

    List<PriceTemplateResponse> list(String callerUserId, String workspaceId);

    PriceTemplateResponse create(String callerUserId, String workspaceId, CreatePriceTemplateRequest request);

    void delete(String callerUserId, String workspaceId, String templateId);
}
