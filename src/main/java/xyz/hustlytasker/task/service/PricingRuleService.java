package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.CreatePricingRuleRequest;
import xyz.hustlytasker.task.dto.request.PricingQuoteRequest;
import xyz.hustlytasker.task.dto.request.UpdatePricingRuleRequest;
import xyz.hustlytasker.task.dto.response.PricingQuoteResponse;
import xyz.hustlytasker.task.dto.response.PricingRuleResponse;

import java.util.List;

/**
 * AF G2 + G3 (OPEN_ITEMS N48 (4), D-AF-28…D-AF-33) — bảng giá của màn Velox, port {@code pricing-rule-actions.ts} + engine
 * {@code pricing-engine.ts} hệ cũ. Đọc: MEMBER+ (LOCKED ⇒ 1271, GRACE vẫn đọc), non-admin nhận config whitelist VND. Ghi: rate limit
 * 60/phút · ADMIN+ · workspace ACTIVE · khoá ghi gói (1270/1271) · gói có {@code VELOX} (1272, Q-AF-9 = (b)) · audit
 * {@code pricing_rule.*}. Id không thuộc workspace đường dẫn ⇒ cùng 404 (1349) như id bịa.
 */
public interface PricingRuleService {

    List<PricingRuleResponse> list(String callerUserId, String workspaceId);

    PricingRuleResponse create(String callerUserId, String workspaceId, CreatePricingRuleRequest request);

    PricingRuleResponse update(String callerUserId, String workspaceId, String ruleId, UpdatePricingRuleRequest request);

    void delete(String callerUserId, String workspaceId, String ruleId);

    PricingRuleResponse setDefault(String callerUserId, String workspaceId, String ruleId);

    /** Q-AF-3 = (c): tính giá ở server, hợp đồng {@code tasks/batch} không đổi. {@code null} = workspace chưa có rule phù hợp. */
    PricingQuoteResponse quote(String callerUserId, String workspaceId, PricingQuoteRequest request);
}
