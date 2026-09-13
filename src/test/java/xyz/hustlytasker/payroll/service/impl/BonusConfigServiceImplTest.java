package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;
import xyz.hustlytasker.payroll.entity.BonusConfig;
import xyz.hustlytasker.payroll.repository.BonusConfigRepository;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F13 Giai đoạn D — pure Mockito. {@link BonusConfigServiceImpl} guards on the pre-existing
 * {@code ProfileAccessService} (D9, no new guard built), and D9's promoted finding — absence of a
 * {@code BonusConfig} row is the COMMON case (measured: 1 row on all of Neon) — must return a default
 * all-disabled shape, not 404.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BonusConfigServiceImplTest {

    @Mock private EntitlementsService entitlementsService; // AF A2: khoá ghi/gate tính năng theo gói

    private static final String PROFILE_ID = "profile-1";
    private static final String CALLER_ID = "caller-1";

    @Mock private ProfileAccessService profileAccessService;
    @Mock private BonusConfigRepository bonusConfigRepository;
    @Mock private AuditLogService auditLogService;

    private BonusConfigServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new BonusConfigServiceImpl(profileAccessService, bonusConfigRepository, auditLogService, entitlementsService);
    }

    @Test
    void getBonusConfig_notProfileAdmin_throws() {
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED))
                .when(profileAccessService).verifyAccess(CALLER_ID, PROFILE_ID, ProfileRole.ADMIN);

        assertThrows(AppException.class, () -> service.getBonusConfig(CALLER_ID, PROFILE_ID));
        verifyNoInteractions(bonusConfigRepository);
    }

    // D9 promoted finding — no row for this profile is the common case, not an error.
    @Test
    void getBonusConfig_noRowForProfile_returnsAllDisabledDefaultNotNotFound() {
        when(bonusConfigRepository.findByProfileId(PROFILE_ID)).thenReturn(Optional.empty());

        BonusConfigResponse response = service.getBonusConfig(CALLER_ID, PROFILE_ID);

        assertNull(response.getId());
        assertEquals(PROFILE_ID, response.getProfileId());
        assertFalse(response.getTop1Enabled());
        assertEquals(BigDecimal.ZERO, response.getTop1Percent());
        assertFalse(response.getTop2Enabled());
        assertFalse(response.getTop3Enabled());
    }

    @Test
    void getBonusConfig_existingRow_returnsIt() {
        BonusConfig config = BonusConfig.builder().id("cfg-1").profileId(PROFILE_ID)
                .top1Enabled(true).top1Percent(BigDecimal.TEN).build();
        when(bonusConfigRepository.findByProfileId(PROFILE_ID)).thenReturn(Optional.of(config));

        BonusConfigResponse response = service.getBonusConfig(CALLER_ID, PROFILE_ID);

        assertEquals("cfg-1", response.getId());
        assertTrue(response.getTop1Enabled());
        assertEquals(BigDecimal.TEN, response.getTop1Percent());
    }

    // updateBonusConfig is a genuine upsert — no separate create endpoint exists (class diagram draws none).
    @Test
    void updateBonusConfig_noExistingRow_createsNewOne() {
        when(bonusConfigRepository.findByProfileId(PROFILE_ID)).thenReturn(Optional.empty());
        when(bonusConfigRepository.save(any(BonusConfig.class))).thenAnswer(inv -> {
            BonusConfig c = inv.getArgument(0);
            if (c.getId() == null) c.setId("cfg-new");
            return c;
        });
        UpdateBonusConfigRequest request = UpdateBonusConfigRequest.builder()
                .top1Enabled(true).top1Percent(BigDecimal.valueOf(15))
                .top2Enabled(true).top2Percent(BigDecimal.TEN)
                .top3Enabled(false).top3Percent(BigDecimal.ZERO)
                .build();

        BonusConfigResponse response = service.updateBonusConfig(CALLER_ID, PROFILE_ID, request);

        assertEquals("cfg-new", response.getId());
        assertEquals(BigDecimal.valueOf(15), response.getTop1Percent());
        verify(profileAccessService).verifyAccess(CALLER_ID, PROFILE_ID, ProfileRole.ADMIN);
        // Giai đoạn D finding — updateBonusConfig changes future bonus payouts but was missing from D3's
        // four audited actions; fixed alongside the rule×path table that surfaced it.
        verify(auditLogService).record(null, PROFILE_ID, CALLER_ID, "payroll.bonus_config_updated", "BonusConfig", "cfg-new");
    }

    @Test
    void updateBonusConfig_existingRow_overwritesInPlace() {
        BonusConfig existing = BonusConfig.builder().id("cfg-1").profileId(PROFILE_ID)
                .top1Enabled(true).top1Percent(BigDecimal.TEN).build();
        when(bonusConfigRepository.findByProfileId(PROFILE_ID)).thenReturn(Optional.of(existing));
        when(bonusConfigRepository.save(any(BonusConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        UpdateBonusConfigRequest request = UpdateBonusConfigRequest.builder()
                .top1Enabled(false).top1Percent(BigDecimal.ZERO)
                .top2Enabled(false).top2Percent(BigDecimal.ZERO)
                .top3Enabled(false).top3Percent(BigDecimal.ZERO)
                .build();

        BonusConfigResponse response = service.updateBonusConfig(CALLER_ID, PROFILE_ID, request);

        assertEquals("cfg-1", response.getId(), "same row updated in place, not a new one");
        assertFalse(response.getTop1Enabled());
    }

    // P7 F1 — bonus_config_updated is recoverable (can be updated again), so its audit write is
    // best-effort: a failure here must not roll back the config change that already happened.
    @Test
    void updateBonusConfig_auditWriteThrows_stillSaves() {
        when(bonusConfigRepository.findByProfileId(PROFILE_ID)).thenReturn(Optional.empty());
        when(bonusConfigRepository.save(any(BonusConfig.class))).thenAnswer(inv -> {
            BonusConfig c = inv.getArgument(0);
            if (c.getId() == null) c.setId("cfg-new");
            return c;
        });
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(any(), anyString(), anyString(), anyString(), anyString(), anyString());
        UpdateBonusConfigRequest request = UpdateBonusConfigRequest.builder()
                .top1Enabled(true).top1Percent(BigDecimal.valueOf(15))
                .top2Enabled(true).top2Percent(BigDecimal.TEN)
                .top3Enabled(false).top3Percent(BigDecimal.ZERO)
                .build();

        BonusConfigResponse response = assertDoesNotThrow(
                () -> service.updateBonusConfig(CALLER_ID, PROFILE_ID, request));

        assertEquals("cfg-new", response.getId());
    }
}
