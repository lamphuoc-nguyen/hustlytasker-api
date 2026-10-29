package xyz.hustlytasker.finance.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.dto.response.BillingProfileResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F14 Giai đoạn D — pure Mockito. {@link BillingProfileServiceImpl} is Profile-scoped (D9-của-F13
 * precedent), so every guard here resolves {@code workspaceId -> profileId} before touching the
 * repository — these tests pin that resolution order and the D8 CRUD shape (no sequence coverage exists
 * for these four actions, see checklist §1 D8).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BillingProfileServiceImplTest {

    @Mock private EntitlementsService entitlementsService; // AF A2: khoá ghi/gate tính năng theo gói

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String PROFILE_ID = "profile-1";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private FinanceProfileResolver financeProfileResolver;
    @Mock private BillingProfileRepository billingProfileRepository;
    @Mock private AuditLogService auditLogService;

    private BillingProfileServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new BillingProfileServiceImpl(workspaceAccessService, financeProfileResolver,
                billingProfileRepository, auditLogService, entitlementsService,
                // AF B2 (N46): ghi đòi Profile ADMIN — mock no-op, luật được ghim ở ProfileLevelWriteRoleIntegrationTest
                mock(xyz.hustlytasker.tenant.service.ProfileAccessService.class),
                // Video review R2: the VIEW_MONEY gate — mock no-op (pinned in MoneyVisibilityIntegrationTest).
                org.mockito.Mockito.mock(xyz.hustlytasker.task.scope.ViewScopeResolver.class));
        when(financeProfileResolver.resolveProfileId(WORKSPACE_ID)).thenReturn(PROFILE_ID);
        // QA S5 (BUG-S5-027): the write path flushes the row before it demotes the other defaults.
        when(billingProfileRepository.saveAndFlush(any(BillingProfile.class))).thenAnswer(inv -> {
            BillingProfile p = inv.getArgument(0);
            if (p.getId() == null) p.setId("bp-1");
            return p;
        });
    }

    private BillingProfileRequest request() {
        return BillingProfileRequest.builder().profileName("Default").beneficiaryName("ABC Co")
                .bankName("Vietcombank").accountNumber("00112233").swiftCode("BFTVVNVX").address("123 St")
                .currency("USD").isDefault(true).build();
    }

    @Test
    void getBillingProfiles_notAdmin_throwsAndTouchesNothingElse() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.getBillingProfiles(ADMIN_ID, WORKSPACE_ID));
        verifyNoInteractions(billingProfileRepository);
    }

    @Test
    void getBillingProfiles_resolvesProfileIdThenListsByIt() {
        when(billingProfileRepository.findByProfileId(PROFILE_ID)).thenReturn(List.of(
                BillingProfile.builder().id("bp-1").profileName("Default").beneficiaryName("ABC")
                        .bankName("VCB").accountNumber("1").profileId(PROFILE_ID).build()));

        List<BillingProfileResponse> result = service.getBillingProfiles(ADMIN_ID, WORKSPACE_ID);

        assertEquals(1, result.size());
        assertEquals("bp-1", result.get(0).getId());
    }

    @Test
    void createBillingProfile_profileIdComesFromResolverNotRequest() {
        BillingProfileResponse response = service.createBillingProfile(ADMIN_ID, WORKSPACE_ID, request());

        assertEquals("bp-1", response.getId());
        assertEquals("ABC Co", response.getBeneficiaryName());
        assertEquals("123 St", response.getAddress(), "undrawn field, but must round-trip since the PDF renderer reads it");
        verify(billingProfileRepository).saveAndFlush(argThat(p -> PROFILE_ID.equals(p.getProfileId())));
        // Giai đoạn D finding — a money-adjacent config change (feeds every future invoice's PAYMENT
        // INFORMATION block) must leave an audit trail, same reasoning as BonusConfigServiceImpl (F13).
        // workspaceId=null since BillingProfile is Profile-scoped, no workspaceId column.
        verify(auditLogService).record(isNull(), eq(PROFILE_ID), eq(ADMIN_ID), eq("finance.billing_profile_created"),
                eq("BillingProfile"), eq("bp-1"));
    }

    @Test
    void createBillingProfile_auditWriteThrows_stillReturnsSuccessResponse() {
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(any(), anyString(), anyString(), anyString(), anyString(), anyString());

        BillingProfileResponse response = assertDoesNotThrow(
                () -> service.createBillingProfile(ADMIN_ID, WORKSPACE_ID, request()));
        assertEquals("bp-1", response.getId());
    }

    @Test
    void updateBillingProfile_notFoundUnderProfile_throws() {
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.updateBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1", request()));
        assertEquals(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND, ex.getErrorCode());
        verify(billingProfileRepository, never()).saveAndFlush(any());
    }

    @Test
    void updateBillingProfile_happyPath_overwritesAllMutableFields() {
        BillingProfile existing = BillingProfile.builder().id("bp-1").profileName("Old").beneficiaryName("Old")
                .bankName("Old").accountNumber("Old").profileId(PROFILE_ID).build();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(existing));

        BillingProfileResponse response = service.updateBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1", request());

        assertEquals("Default", response.getProfileName());
        assertEquals("ABC Co", response.getBeneficiaryName());
        assertEquals("Vietcombank", response.getBankName());
        assertTrue(response.getIsDefault());
        verify(auditLogService).record(isNull(), eq(PROFILE_ID), eq(ADMIN_ID), eq("finance.billing_profile_updated"),
                eq("BillingProfile"), eq("bp-1"));
    }

    /**
     * QA S5 (BUG-S5-027) — one Default per agency. "Make default" on a second profile only ever set its own flag, so
     * the agency ended up with two rows marked {@code isDefault} (still two after a reload: data, not display) and
     * "the default bank details" became ambiguous. Clearing the others is part of the same write.
     */
    @Test
    void savingADefault_demotesEveryOtherDefaultOfTheAgency() {
        BillingProfile existing = BillingProfile.builder().id("bp-1").profileId(PROFILE_ID).build();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(existing));

        service.updateBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1", request());
        verify(billingProfileRepository).clearOtherDefaults(PROFILE_ID, "bp-1");

        service.createBillingProfile(ADMIN_ID, WORKSPACE_ID, request());
        verify(billingProfileRepository, times(2)).clearOtherDefaults(eq(PROFILE_ID), anyString());
    }

    /** Turning the flag off demotes nobody: the agency can be left without a default on purpose. */
    @Test
    void savingANonDefault_touchesTheOtherProfiles_not() {
        BillingProfile existing = BillingProfile.builder().id("bp-1").profileId(PROFILE_ID).isDefault(true).build();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(existing));

        service.updateBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1",
                BillingProfileRequest.builder().profileName("Second").beneficiaryName("ABC Co").bankName("VCB")
                        .accountNumber("00112233").isDefault(false).build());

        verify(billingProfileRepository, never()).clearOtherDefaults(anyString(), anyString());
    }

    /**
     * OPEN_ITEMS N70 (e2e 2026-10-28) — Jackson dựng body bằng constructor rỗng rồi gọi setter, nên mặc định nào chỉ nằm
     * trên builder không bao giờ được áp: POST đúng 4 trường bắt buộc từng ghi NULL vào {@code "isDefault"} (NOT NULL)
     * ⇒ 400 "Dữ liệu vi phạm ràng buộc". Mặc định nay ở service, một chỗ duy nhất.
     */
    private static BillingProfileRequest onlyTheFourRequiredFields() {
        BillingProfileRequest r = new BillingProfileRequest();
        r.setProfileName("Minimal");
        r.setBeneficiaryName("ABC Co");
        r.setBankName("VCB");
        r.setAccountNumber("00112233");
        return r;
    }

    @Test
    void createWithOnlyTheFourRequiredFields_defaultsIsDefaultFalseAndCurrencyDollar() {
        BillingProfileResponse response = service.createBillingProfile(ADMIN_ID, WORKSPACE_ID, onlyTheFourRequiredFields());

        assertEquals(Boolean.FALSE, response.getIsDefault());
        assertEquals("$", response.getCurrency());
        verify(billingProfileRepository).saveAndFlush(argThat(p -> Boolean.FALSE.equals(p.getIsDefault()) && "$".equals(p.getCurrency())));
        verify(billingProfileRepository, never()).clearOtherDefaults(anyString(), anyString());
    }

    /** Đúng đường của POST: body JSON thiếu hai trường, dựng bằng Jackson thật (không qua builder). */
    @Test
    void createFromJsonWithOnlyTheFourRequiredFields_defaultsIsDefaultFalseAndCurrencyDollar() {
        BillingProfileRequest fromJson = tools.jackson.databind.json.JsonMapper.builder().build().readValue(
                "{\"profileName\":\"Minimal\",\"beneficiaryName\":\"ABC Co\",\"bankName\":\"ACB\",\"accountNumber\":\"9876543210\"}",
                BillingProfileRequest.class);

        BillingProfileResponse response = service.createBillingProfile(ADMIN_ID, WORKSPACE_ID, fromJson);

        assertEquals(Boolean.FALSE, response.getIsDefault());
        assertEquals("$", response.getCurrency());
    }

    @Test
    void createWithBlankCurrency_fallsBackToDollar() {
        BillingProfileRequest r = onlyTheFourRequiredFields();
        r.setCurrency("  ");

        assertEquals("$", service.createBillingProfile(ADMIN_ID, WORKSPACE_ID, r).getCurrency());
    }

    /** Update thiếu {@code currency}/{@code isDefault} giữ giá trị đang có — không ghi đè thành mặc định. */
    @Test
    void updateWithoutCurrencyOrIsDefault_keepsTheStoredValues() {
        BillingProfile existing = BillingProfile.builder().id("bp-1").profileName("Old").beneficiaryName("Old")
                .bankName("Old").accountNumber("Old").currency("VND").isDefault(true).profileId(PROFILE_ID).build();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(existing));

        BillingProfileResponse response = service.updateBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1", onlyTheFourRequiredFields());

        assertEquals("VND", response.getCurrency());
        assertEquals(Boolean.TRUE, response.getIsDefault());
        assertEquals("Minimal", response.getProfileName());
    }

    @Test
    void deleteBillingProfile_notFoundUnderProfile_throws() {
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.empty());

        assertThrows(AppException.class, () -> service.deleteBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1"));
        verify(billingProfileRepository, never()).delete(any());
    }

    @Test
    void deleteBillingProfile_happyPath_deletes() {
        BillingProfile existing = BillingProfile.builder().id("bp-1").profileId(PROFILE_ID).build();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(existing));

        service.deleteBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1");

        verify(billingProfileRepository).delete(existing);
        verify(auditLogService).record(isNull(), eq(PROFILE_ID), eq(ADMIN_ID), eq("finance.billing_profile_deleted"),
                eq("BillingProfile"), eq("bp-1"));
    }

    // OC D4 (OPEN_ITEMS N19, Q-OC-15 = b): khác created/updated (vẫn best-effort — hàng ở lại tự kể), audit của XOÁ CỨNG là
    // TRẦN: method nay @Transactional, lỗi audit ném ra để rollback lệnh xoá (rollback thật chứng minh ở
    // FinanceHardDeleteAuditIntegrationTest).
    @Test
    void deleteBillingProfile_auditWriteThrows_propagatesSoTheTransactionRollsBack() {
        BillingProfile existing = BillingProfile.builder().id("bp-1").profileId(PROFILE_ID).build();
        when(billingProfileRepository.findByIdAndProfileId("bp-1", PROFILE_ID)).thenReturn(Optional.of(existing));
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(any(), anyString(), anyString(), anyString(), anyString(), anyString());

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.deleteBillingProfile(ADMIN_ID, WORKSPACE_ID, "bp-1"));
        assertEquals("audit down", ex.getMessage());
    }
}
