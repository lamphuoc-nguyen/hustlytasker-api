package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.audit.TaskAuditPort;
import xyz.hustlytasker.task.dto.request.CreatePricingRuleRequest;
import xyz.hustlytasker.task.dto.request.PricingQuoteRequest;
import xyz.hustlytasker.task.dto.request.UpdatePricingRuleRequest;
import xyz.hustlytasker.task.dto.response.PricingQuoteResponse;
import xyz.hustlytasker.task.dto.response.PricingRuleResponse;
import xyz.hustlytasker.task.entity.PricingRule;
import xyz.hustlytasker.task.pricing.PriceQuote;
import xyz.hustlytasker.task.pricing.PricingEngine;
import xyz.hustlytasker.task.pricing.PricingRuleConfig;
import xyz.hustlytasker.task.pricing.PricingRuleConfigException;
import xyz.hustlytasker.task.repository.PricingRuleRepository;
import xyz.hustlytasker.task.service.PricingRuleService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * AF G2 + G3 — xem {@link PricingRuleService}. Mọi luật nội dung config nằm ở {@link PricingRuleConfig#parse} (một parser cho cả
 * validate lẫn engine, D-AF-29); lớp này chỉ giữ guard, transaction và audit.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PricingRuleServiceImpl implements PricingRuleService {

    static final String FEATURE = "VELOX";
    static final String TARGET_TYPE = "PricingRule";
    static final String DEFAULT_INDEX = "PricingRule_workspaceId_default_key";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final PricingRuleRepository pricingRuleRepository;
    private final RateLimitService rateLimitService;
    private final TaskAuditPort taskAuditPort;
    private final ObjectMapper objectMapper;

    private record Access(Workspace workspace, boolean admin) {
    }

    // ---------------------------------------------------------------------------------------------------------------
    // đọc
    // ---------------------------------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<PricingRuleResponse> list(String callerUserId, String workspaceId) {
        Access access = readAccess(callerUserId, workspaceId);
        List<PricingRule> rules = pricingRuleRepository.findByWorkspaceIdOrderByIsDefaultDescSortOrderAscCreatedAtAsc(workspaceId);
        Map<Integer, String> clientNames = clientNames(rules);
        return rules.stream()
                .map(rule -> toResponse(rule, access.admin(), rule.getClientId() == null ? null : clientNames.get(rule.getClientId())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PricingQuoteResponse quote(String callerUserId, String workspaceId, PricingQuoteRequest request) {
        Access access = readAccess(callerUserId, workspaceId);
        // Cùng gate với createTaskBatch/helper Velox — quote là một bước của chính màn đó (Q-AF-9 = (b)).
        entitlementsService.requireFeature(access.workspace().getProfileId(), FEATURE);

        PricingRule rule;
        if (request.getRuleId() != null && !request.getRuleId().isBlank()) {
            rule = pricingRuleRepository.findByIdAndWorkspaceId(request.getRuleId().trim(), workspaceId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRICING_RULE_NOT_FOUND));
        } else {
            rule = pickLikeTheLegacyScreen(workspaceId, request.getClientId());
            if (rule == null) {
                return null;
            }
        }
        PricingRuleConfig config = parseStoredOrThrow(rule);
        int duration = request.getDurationSeconds() == null ? 0 : request.getDurationSeconds();
        if (config.needsDuration() && duration <= 0) {
            throw new AppException(ErrorCode.PRICING_QUOTE_DURATION_REQUIRED);
        }
        PriceQuote quote = PricingEngine.quote(config, duration);
        return PricingQuoteResponse.builder()
                .ruleId(rule.getId())
                .ruleName(rule.getName())
                .ruleType(rule.getRuleType())
                .durationSeconds(config.needsDuration() ? duration : null)
                .priceUSD(access.admin() ? quote.priceUSD() : null)
                .wageVND(quote.wageVND())
                .build();
    }

    /**
     * {@code QuickCreateMode.tsx:219-233}: không có client ⇒ chỉ rule chung; có client ⇒ rule của client đó HOẶC rule chung; trong
     * tập đó lấy rule mặc định, không có thì rule đầu (danh sách đã sắp default → sortOrder → createdAt).
     */
    private PricingRule pickLikeTheLegacyScreen(String workspaceId, Integer clientId) {
        return pricingRuleRepository.findByWorkspaceIdOrderByIsDefaultDescSortOrderAscCreatedAtAsc(workspaceId).stream()
                .filter(rule -> rule.getClientId() == null || (clientId != null && clientId.equals(rule.getClientId())))
                .findFirst()
                .orElse(null);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // ghi
    // ---------------------------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public PricingRuleResponse create(String callerUserId, String workspaceId, CreatePricingRuleRequest request) {
        Workspace workspace = writeAccess(callerUserId, workspaceId);
        PricingRuleConfig config = parseOrThrow(request.getRuleType(), request.getConfig());
        Integer clientId = requireClientOfProfile(request.getClientId(), workspace.getProfileId());
        boolean makeDefault = Boolean.TRUE.equals(request.getIsDefault());

        PricingRule rule = PricingRule.builder()
                .name(request.getName().trim())
                .clientId(clientId)
                .workspaceId(workspaceId)
                .profileId(workspace.getProfileId())
                .ruleType(config.type().code())
                .config(toJson(config))
                .isDefault(makeDefault)
                .sortOrder(request.getSortOrder() == null ? 0 : request.getSortOrder())
                .build();
        if (makeDefault) {
            pricingRuleRepository.clearOtherDefaults(workspaceId, "");
        }
        PricingRule saved = flushOrDefaultConflict(() -> pricingRuleRepository.saveAndFlush(rule));
        audit(workspace, callerUserId, "pricing_rule.created", saved.getId());
        return toResponse(saved, true, clientName(clientId));
    }

    @Override
    @Transactional
    public PricingRuleResponse update(String callerUserId, String workspaceId, String ruleId, UpdatePricingRuleRequest request) {
        Workspace workspace = writeAccess(callerUserId, workspaceId);
        PricingRule rule = load(ruleId, workspaceId);
        if (request.isEmptyPatch()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "không có trường nào để sửa");
        }

        // D-AF-30: đổi loại mà không gửi config ⇒ config cũ chắc chắn không hợp loại mới.
        String effectiveType = request.isRuleTypeProvided() ? request.getRuleType() : rule.getRuleType();
        if (request.isRuleTypeProvided() && !request.isConfigProvided() && !Objects.equals(effectiveType, rule.getRuleType())) {
            throw new AppException(ErrorCode.PRICING_RULE_CONFIG_INVALID, "đổi ruleType phải gửi kèm config mới");
        }
        if (request.isRuleTypeProvided() || request.isConfigProvided()) {
            Map<String, Object> raw = request.isConfigProvided() ? request.getConfig() : readStored(rule);
            PricingRuleConfig config = parseOrThrow(effectiveType, raw);
            rule.setRuleType(config.type().code());
            rule.setConfig(toJson(config));
        }
        if (request.isNameProvided()) {
            if (request.getName() == null || request.getName().isBlank()) {
                throw new AppException(ErrorCode.BAD_REQUEST, "name không được rỗng");
            }
            rule.setName(request.getName().trim());
        }
        if (request.isClientIdProvided()) {
            rule.setClientId(requireClientOfProfile(request.getClientId(), workspace.getProfileId()));
        }
        if (request.isSortOrderProvided()) {
            if (request.getSortOrder() == null) {
                throw new AppException(ErrorCode.BAD_REQUEST, "sortOrder không được null");
            }
            rule.setSortOrder(request.getSortOrder());
        }
        if (request.isDefaultProvided()) {
            if (request.getIsDefault() == null) {
                throw new AppException(ErrorCode.BAD_REQUEST, "isDefault không được null");
            }
            if (request.getIsDefault()) {
                pricingRuleRepository.clearOtherDefaults(workspaceId, rule.getId());
            }
            rule.setIsDefault(request.getIsDefault());
        }
        PricingRule saved = flushOrDefaultConflict(() -> pricingRuleRepository.saveAndFlush(rule));
        audit(workspace, callerUserId, "pricing_rule.updated", saved.getId());
        return toResponse(saved, true, clientName(saved.getClientId()));
    }

    @Override
    @Transactional
    public void delete(String callerUserId, String workspaceId, String ruleId) {
        Workspace workspace = writeAccess(callerUserId, workspaceId);
        PricingRule rule = load(ruleId, workspaceId);
        // Xoá cứng như hệ cũ (D-AF-34): dữ liệu cấu hình, Task không tham chiếu rule ⇒ không mồ côi; audit giữ dấu vết.
        pricingRuleRepository.delete(rule);
        pricingRuleRepository.flush();
        audit(workspace, callerUserId, "pricing_rule.deleted", ruleId);
    }

    @Override
    @Transactional
    public PricingRuleResponse setDefault(String callerUserId, String workspaceId, String ruleId) {
        Workspace workspace = writeAccess(callerUserId, workspaceId);
        PricingRule rule = load(ruleId, workspaceId);
        pricingRuleRepository.clearOtherDefaults(workspaceId, rule.getId());
        rule.setIsDefault(true);
        PricingRule saved = flushOrDefaultConflict(() -> pricingRuleRepository.saveAndFlush(rule));
        audit(workspace, callerUserId, "pricing_rule.set_default", saved.getId());
        return toResponse(saved, true, clientName(saved.getClientId()));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // guard
    // ---------------------------------------------------------------------------------------------------------------

    private Access readAccess(String callerUserId, String workspaceId) {
        // verifyAccess đã hỏi khoá LOCKED theo gói (A3); GRACE vẫn đọc.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        // AF-5: admin = role WorkspaceMember, không suy từ Profile role như hệ cũ (cùng vị ngữ TaskFieldMasker).
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> member.getRole().isAtLeast(WorkspaceRole.ADMIN))
                .orElse(false);
        return new Access(workspace, admin);
    }

    /** Thứ tự chốt ở G2: rate limit → ADMIN → workspace ACTIVE → khoá ghi gói → gate VELOX. */
    private Workspace writeAccess(String callerUserId, String workspaceId) {
        if (!rateLimitService.isPricingWriteAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), FEATURE);
        return workspace;
    }

    /** G3-IDOR: id lạ và id của workspace khác ⇒ cùng 1349, cùng body. */
    private PricingRule load(String ruleId, String workspaceId) {
        return pricingRuleRepository.findByIdAndWorkspaceId(ruleId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PRICING_RULE_NOT_FOUND));
    }

    /** Hệ cũ: client phải ACTIVE và thuộc profile của workspace; {@code null} = rule chung. */
    private Integer requireClientOfProfile(Integer clientId, String profileId) {
        if (clientId == null) {
            return null;
        }
        clientRepository.findByIdAndStatusAndProfileId(clientId, "ACTIVE", profileId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_CLIENT_INVALID));
        return clientId;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // config
    // ---------------------------------------------------------------------------------------------------------------

    private static PricingRuleConfig parseOrThrow(String ruleType, Map<String, Object> raw) {
        try {
            return PricingRuleConfig.parse(ruleType, raw);
        } catch (PricingRuleConfigException e) {
            throw new AppException(ErrorCode.PRICING_RULE_CONFIG_INVALID, e.getMessage());
        }
    }

    private PricingRuleConfig parseStoredOrThrow(PricingRule rule) {
        try {
            return PricingRuleConfig.parse(rule.getRuleType(), readStored(rule));
        } catch (PricingRuleConfigException e) {
            log.error("pricing_rule.stored_config_invalid ruleId={} reason={}", rule.getId(), e.getMessage());
            throw new AppException(ErrorCode.PRICING_RULE_CONFIG_INVALID, "bảng giá đã lưu không đọc được — sửa lại config trước");
        }
    }

    private Map<String, Object> readStored(PricingRule rule) {
        try {
            Map<String, Object> map = objectMapper.readValue(rule.getConfig(), MAP);
            return map == null ? new HashMap<>() : map;
        } catch (RuntimeException e) {
            throw new PricingRuleConfigException("config đã lưu không phải object JSON");
        }
    }

    private String toJson(PricingRuleConfig config) {
        return objectMapper.writeValueAsString(config.toMap(true));
    }

    /**
     * D-AF-32: partial unique index V27 bắt hai lượt đặt default song song — bên thua nhận 23505 ⇒ 1351. Mọi vi phạm khác đi tiếp
     * lên handler chung (F02-1 backstop), vì ở đây không lường trước constraint nào khác.
     */
    private static PricingRule flushOrDefaultConflict(Supplier<PricingRule> write) {
        try {
            return write.get();
        } catch (DataIntegrityViolationException e) {
            String message = String.valueOf(e.getMostSpecificCause().getMessage());
            if (message.contains(DEFAULT_INDEX)) {
                throw new AppException(ErrorCode.PRICING_RULE_DEFAULT_CONFLICT);
            }
            throw e;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // response + audit
    // ---------------------------------------------------------------------------------------------------------------

    private PricingRuleResponse toResponse(PricingRule rule, boolean admin, String clientName) {
        Map<String, Object> config;
        try {
            config = PricingRuleConfig.parse(rule.getRuleType(), readStored(rule)).toMap(admin);
        } catch (PricingRuleConfigException e) {
            // Đường đọc không nổ 500 vì một hàng hỏng (G1: 2 hàng thật đều qua) — trả config rỗng, log để dọn.
            log.error("pricing_rule.stored_config_invalid ruleId={} reason={}", rule.getId(), e.getMessage());
            config = Map.of();
        }
        return PricingRuleResponse.builder()
                .id(rule.getId())
                .name(rule.getName())
                .clientId(rule.getClientId())
                .clientName(clientName)
                .ruleType(rule.getRuleType())
                .config(config)
                .isDefault(rule.getIsDefault())
                .sortOrder(rule.getSortOrder())
                .createdAt(rule.getCreatedAt())
                .updatedAt(rule.getUpdatedAt())
                .build();
    }

    private Map<Integer, String> clientNames(List<PricingRule> rules) {
        List<Integer> ids = rules.stream().map(PricingRule::getClientId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            // Map.of() rỗng ném NPE ở get(null) — lượt xanh đầu 2026-09-15 bắt được với rule chung (clientId null).
            return new HashMap<>();
        }
        return clientRepository.findAllById(ids).stream().collect(Collectors.toMap(Client::getId, Client::getName, (a, b) -> a));
    }

    private String clientName(Integer clientId) {
        return clientId == null ? null : clientRepository.findById(clientId).map(Client::getName).orElse(null);
    }

    /** P7 F1 best-effort: {@code record} là REQUIRES_NEW nên một dòng audit hỏng không kéo rollback nghiệp vụ. */
    private void audit(Workspace workspace, String callerUserId, String action, String ruleId) {
        try {
            taskAuditPort.record(workspace.getId(), workspace.getProfileId(), callerUserId, action, TARGET_TYPE, ruleId);
        } catch (RuntimeException e) {
            log.warn("pricing_rule.audit_write_failed action={} ruleId={}", action, ruleId, e);
        }
    }
}
