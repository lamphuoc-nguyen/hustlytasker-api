package xyz.hustlytasker.portal.sharelink;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.repository.ClientShareLinkUnlockRepository;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * P7 F1 — pins the "audit write is best-effort" behaviour (all three call sites here are recoverable:
 * revoke undoes create, clearing undoes setting a passphrase and vice versa) so a failed
 * {@code AuditLogService.record} never blocks the share-link write that already happened. No unit test
 * existed for this class before (only the {@code crm.service.impl.ShareLinkAdminServiceImplTest} gate
 * wrapper was covered) — see {@code HISTORY_CODE_REVIEWS.md} §13.16 (P7-15).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientShareLinkAdminServiceImplTest {

    private static final String PROFILE_ID = "profile-1";
    private static final String CALLER_ID = "caller-1";
    private static final int CLIENT_ID = 1;
    private static final String LINK_ID = "link-1";

    @Mock private ClientShareLinkRepository clientShareLinkRepository;
    @Mock private ClientShareLinkUnlockRepository clientShareLinkUnlockRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private AuditLogService auditLogService;
    @Mock private PasswordEncoder passwordEncoder;

    private ClientShareLinkAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ClientShareLinkAdminServiceImpl(clientShareLinkRepository, clientShareLinkUnlockRepository, clientRepository,
                auditLogService, passwordEncoder);
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(any(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    private Client activeClient() {
        return Client.builder().id(CLIENT_ID).profileId(PROFILE_ID).status("ACTIVE").build();
    }

    private ClientShareLink link() {
        return ClientShareLink.builder().id(LINK_ID).clientId(CLIENT_ID).profileId(PROFILE_ID)
                .createdAt(LocalDateTime.now()).accessCount(0).build();
    }

    @Test
    void createClientShareLink_auditWriteThrows_stillCreatesAndReturnsToken() {
        when(clientRepository.findByIdAndStatusAndProfileId(CLIENT_ID, "ACTIVE", PROFILE_ID))
                .thenReturn(Optional.of(activeClient()));
        when(clientShareLinkRepository.save(any(ClientShareLink.class))).thenAnswer(inv -> inv.getArgument(0));

        ClientShareLinkAdminService.CreatedShareLink result = assertDoesNotThrow(
                () -> service.createClientShareLink(CLIENT_ID, PROFILE_ID, CALLER_ID));

        assertNotNull(result.rawToken());
        verify(clientShareLinkRepository).save(any(ClientShareLink.class));
    }

    @Test
    void revokeClientShareLink_auditWriteThrows_stillRevokes() {
        ClientShareLink link = link();
        when(clientShareLinkRepository.findByIdAndProfileId(LINK_ID, PROFILE_ID)).thenReturn(Optional.of(link));

        assertDoesNotThrow(() -> service.revokeClientShareLink(LINK_ID, PROFILE_ID, CALLER_ID));

        assertNotNull(link.getRevokedAt());
    }

    @Test
    void setClientShareLinkPassphrase_auditWriteThrows_stillSets() {
        ClientShareLink link = link();
        when(clientShareLinkRepository.findByIdAndProfileId(LINK_ID, PROFILE_ID)).thenReturn(Optional.of(link));
        when(passwordEncoder.encode("secret")).thenReturn("hashed");

        assertDoesNotThrow(() -> service.setClientShareLinkPassphrase(LINK_ID, PROFILE_ID, "secret", CALLER_ID));

        assertEquals("hashed", link.getPassphraseHash());
    }
}
