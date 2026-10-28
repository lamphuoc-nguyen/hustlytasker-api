package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.task.dto.request.CreatePriceTemplateRequest;
import xyz.hustlytasker.task.dto.response.PriceTemplateResponse;
import xyz.hustlytasker.task.entity.PriceTemplate;
import xyz.hustlytasker.task.repository.PriceTemplateRepository;
import xyz.hustlytasker.task.service.PriceTemplateService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;

/** AF G4 — xem {@link PriceTemplateService}. Cùng guard với {@link PricingRuleServiceImpl}. */
@Service
@RequiredArgsConstructor
@Slf4j
public class PriceTemplateServiceImpl implements PriceTemplateService {

    static final String TARGET_TYPE = "PriceTemplate";

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;
    private final EntitlementsService entitlementsService;
    private final PriceTemplateRepository priceTemplateRepository;
    private final RateLimitService rateLimitService;
    private final AuditPort taskAuditPort;

    @Override
    @Transactional(readOnly = true)
    public List<PriceTemplateResponse> list(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        boolean admin = viewScopeResolver.money(callerUserId, workspaceId).workspaceWide();
        return priceTemplateRepository.findByWorkspaceIdOrderBySortOrderAscCreatedAtAsc(workspaceId).stream()
                .map(template -> toResponse(template, admin))
                .toList();
    }

    @Override
    @Transactional
    public PriceTemplateResponse create(String callerUserId, String workspaceId, CreatePriceTemplateRequest request) {
        Workspace workspace = writeAccess(callerUserId, workspaceId);
        if (request.getPriceUSD() == null && request.getWageVND() == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "cần ít nhất một trong priceUSD hoặc wageVND");
        }
        // QA S5 (BUG-S5-008, cùng nhóm nguyên nhân): {@link #toResponse} che priceUSD khi Money = Off, nhưng đường GHI lại
        // nhận nó — một Supervisor Money = Off vẫn đặt được giá khách cho cả workspace. Đọc che thì ghi phải chặn.
        if (request.getPriceUSD() != null && !viewScopeResolver.money(callerUserId, workspaceId).workspaceWide()) {
            throw new AppException(ErrorCode.VIEW_NOT_PERMITTED);
        }
        // D-AF-34: khoá theo workspace rồi mới đếm — hai lượt tạo song song ở 14 không cho ra 16.
        priceTemplateRepository.acquireAdvisoryLock("price-template:" + workspaceId);
        long count = priceTemplateRepository.countByWorkspaceId(workspaceId);
        if (count >= MAX_TEMPLATES_PER_WORKSPACE) {
            throw new AppException(ErrorCode.PRICE_TEMPLATE_LIMIT_REACHED);
        }
        PriceTemplate saved = priceTemplateRepository.saveAndFlush(PriceTemplate.builder()
                .name(request.getName().trim())
                .priceUSD(request.getPriceUSD())
                .wageVND(request.getWageVND())
                .sortOrder((int) count)
                .workspaceId(workspaceId)
                .build());
        audit(workspace, callerUserId, "price_template.created", saved.getId());
        return toResponse(saved, viewScopeResolver.money(callerUserId, workspaceId).workspaceWide());
    }

    @Override
    @Transactional
    public void delete(String callerUserId, String workspaceId, String templateId) {
        Workspace workspace = writeAccess(callerUserId, workspaceId);
        PriceTemplate template = priceTemplateRepository.findByIdAndWorkspaceId(templateId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PRICE_TEMPLATE_NOT_FOUND));
        priceTemplateRepository.delete(template);
        priceTemplateRepository.flush();
        audit(workspace, callerUserId, "price_template.deleted", templateId);
    }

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
        entitlementsService.requireFeature(workspace.getProfileId(), PricingRuleServiceImpl.FEATURE);
        return workspace;
    }

    private static PriceTemplateResponse toResponse(PriceTemplate template, boolean admin) {
        return PriceTemplateResponse.builder()
                .id(template.getId())
                .name(template.getName())
                .priceUSD(admin ? template.getPriceUSD() : null)
                .wageVND(template.getWageVND())
                .sortOrder(template.getSortOrder())
                .createdAt(template.getCreatedAt())
                .build();
    }

    private void audit(Workspace workspace, String callerUserId, String action, String templateId) {
        try {
            taskAuditPort.record(workspace.getId(), workspace.getProfileId(), callerUserId, action, TARGET_TYPE, templateId);
        } catch (RuntimeException e) {
            log.warn("price_template.audit_write_failed action={} templateId={}", action, templateId, e);
        }
    }
}
