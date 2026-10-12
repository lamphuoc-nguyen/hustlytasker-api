package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — bonus tiers (plan §2.4, §4.5): Profile ADMIN guard, read gates the feature only, write also the
 * plan's write lock; every broken rule answers 1596; the list is replaced as a whole (bulk delete, then the new rows).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BonusConfigServiceImplTest {

    private static final String PROFILE_ID = "profile-1";
    private static final String CALLER_ID = "caller-1";

    @Mock private ProfileAccessService profileAccessService;
    @Mock private BonusTierRepository bonusTierRepository;
    @Mock private AuditLogService auditLogService;
    @Mock private EntitlementsService entitlementsService;

    private BonusConfigServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new BonusConfigServiceImpl(profileAccessService, bonusTierRepository, auditLogService, entitlementsService);
        when(bonusTierRepository.saveAll(anyList())).thenAnswer(inv -> new ArrayList<>(inv.<List<BonusTier>>getArgument(0)));
    }

    private static UpdateBonusConfigRequest.Tier tier(Integer rank, Boolean enabled, String percent) {
        return UpdateBonusConfigRequest.Tier.builder().rank(rank).enabled(enabled)
                .percent(percent != null ? new BigDecimal(percent) : null).build();
    }

    private static UpdateBonusConfigRequest request(UpdateBonusConfigRequest.Tier... tiers) {
        return UpdateBonusConfigRequest.builder().tiers(new ArrayList<>(List.of(tiers))).build();
    }

    @Test
    void get_notProfileAdmin_throwsBeforeReadingAnything() {
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED))
                .when(profileAccessService).verifyAccess(CALLER_ID, PROFILE_ID, ProfileRole.ADMIN);

        assertThrows(AppException.class, () -> service.getBonusConfig(CALLER_ID, PROFILE_ID));
        verifyNoInteractions(bonusTierRepository);
    }

    @Test
    void get_noTier_isAnEmptyList_notAnError_andGatesTheFeatureOnly() {
        when(bonusTierRepository.findByProfileIdOrderByRankAsc(PROFILE_ID)).thenReturn(List.of());

        BonusConfigResponse response = service.getBonusConfig(CALLER_ID, PROFILE_ID);

        assertEquals(PROFILE_ID, response.getProfileId());
        assertEquals(10, response.getMaxTiers());
        assertTrue(response.getTiers().isEmpty());
        verify(entitlementsService).requireFeature(PROFILE_ID, "PAYROLL_FULL");
        verify(entitlementsService, never()).assertWriteAllowed(any());
    }

    @Test
    void update_replacesTheWholeList_deleteFirst_rankOrder_percentsCleaned() {
        when(bonusTierRepository.findByProfileIdOrderByRankAsc(PROFILE_ID)).thenReturn(List.of(
                BonusTier.builder().profileId(PROFILE_ID).rank(1).enabled(true).percent(new BigDecimal("5")).build()));

        BonusConfigResponse response = service.updateBonusConfig(CALLER_ID, PROFILE_ID,
                request(tier(3, false, "2.500"), tier(1, true, "10"), tier(2, true, "0")));

        InOrder order = inOrder(entitlementsService, bonusTierRepository);
        order.verify(entitlementsService).assertWriteAllowed(PROFILE_ID);
        order.verify(entitlementsService).requireFeature(PROFILE_ID, "PAYROLL_FULL");
        order.verify(bonusTierRepository).deleteByProfileId(PROFILE_ID);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BonusTier>> saved = ArgumentCaptor.forClass(List.class);
        order.verify(bonusTierRepository).saveAll(saved.capture());
        assertEquals(List.of(1, 2, 3), saved.getValue().stream().map(BonusTier::getRank).toList());
        assertTrue(saved.getValue().stream().allMatch(t -> PROFILE_ID.equals(t.getProfileId())));

        assertEquals(List.of(1, 2, 3), response.getTiers().stream().map(BonusConfigResponse.Tier::getRank).toList());
        assertEquals(new BigDecimal("2.5"), response.getTiers().get(2).getPercent());
        assertEquals(false, response.getTiers().get(2).getEnabled());
        verify(auditLogService).record(isNull(), eq(PROFILE_ID), eq(CALLER_ID), eq("payroll.bonus_config_updated"),
                eq("BonusTier"), eq(PROFILE_ID), anyMap(), anyMap());
    }

    @Test
    void update_emptyList_meansNoBonus_andIsAllowed() {
        BonusConfigResponse response = service.updateBonusConfig(CALLER_ID, PROFILE_ID, request());
        assertTrue(response.getTiers().isEmpty());
        verify(bonusTierRepository).deleteByProfileId(PROFILE_ID);
    }

    @Test
    void update_tenTiersAllowed_elevenRefused() {
        UpdateBonusConfigRequest.Tier[] ten = IntStream.rangeClosed(1, 10).mapToObj(r -> tier(r, true, "1"))
                .toArray(UpdateBonusConfigRequest.Tier[]::new);
        assertEquals(10, service.updateBonusConfig(CALLER_ID, PROFILE_ID, request(ten)).getTiers().size());

        List<UpdateBonusConfigRequest.Tier> eleven = new ArrayList<>(List.of(ten));
        eleven.add(tier(10, true, "1"));
        assertInvalid(UpdateBonusConfigRequest.builder().tiers(eleven).build());
    }

    @Test
    void update_everyBrokenRule_is1596_andWritesNothing() {
        assertInvalid(UpdateBonusConfigRequest.builder().tiers(null).build());
        assertInvalid(null);
        assertInvalid(request(tier(null, true, "1")));
        assertInvalid(request(tier(0, true, "1")));
        assertInvalid(request(tier(11, true, "1")));
        assertInvalid(request(tier(1, true, "1"), tier(1, false, "2")));
        assertInvalid(request(tier(1, null, "1")));
        assertInvalid(request(tier(1, true, null)));
        assertInvalid(request(tier(1, true, "-0.01")));
        assertInvalid(request(tier(1, true, "100.01")));
        List<UpdateBonusConfigRequest.Tier> withNull = new ArrayList<>();
        withNull.add(null);
        assertInvalid(UpdateBonusConfigRequest.builder().tiers(withNull).build());

        verify(bonusTierRepository, never()).deleteByProfileId(any());
        verify(bonusTierRepository, never()).saveAll(anyList());
    }

    @Test
    void update_boundaries_0and100_areValid() {
        assertEquals(2, service.updateBonusConfig(CALLER_ID, PROFILE_ID, request(tier(1, true, "100"), tier(2, true, "0")))
                .getTiers().size());
    }

    @Test
    void update_writeLockedPlan_refusedBeforeValidationOrWrite() {
        doThrow(new AppException(ErrorCode.BILLING_READ_ONLY)).when(entitlementsService).assertWriteAllowed(PROFILE_ID);

        AppException e = assertThrows(AppException.class,
                () -> service.updateBonusConfig(CALLER_ID, PROFILE_ID, request(tier(99, true, "1"))));
        assertEquals(ErrorCode.BILLING_READ_ONLY, e.getErrorCode());
        verify(bonusTierRepository, never()).deleteByProfileId(any());
    }

    @Test
    void update_auditFailure_doesNotUndoTheWrite() {
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any(), any(), any(), any(), any(), any(),
                any(), any());

        BonusConfigResponse response = service.updateBonusConfig(CALLER_ID, PROFILE_ID, request(tier(1, true, "10")));
        assertEquals(1, response.getTiers().size());
    }

    private void assertInvalid(UpdateBonusConfigRequest request) {
        AppException e = assertThrows(AppException.class, () -> service.updateBonusConfig(CALLER_ID, PROFILE_ID, request));
        assertEquals(ErrorCode.BONUS_TIER_INVALID, e.getErrorCode());
        assertEquals(1596, e.getErrorCode().getCode());
    }
}
