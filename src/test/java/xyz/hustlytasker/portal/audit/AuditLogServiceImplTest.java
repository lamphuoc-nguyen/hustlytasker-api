package xyz.hustlytasker.portal.audit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Status automation v2 (spec 7.1) — the before/after form of {@link AuditLogService#record}. */
class AuditLogServiceImplTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final AuditLogRepository repository = mock(AuditLogRepository.class);
    private final AuditLogServiceImpl service = new AuditLogServiceImpl(repository,
            Clock.fixed(Instant.parse("2026-10-03T08:00:00Z"), ZoneOffset.UTC), MAPPER);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private AuditLog saved() {
        ArgumentCaptor<AuditLog> row = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository).save(row.capture());
        return row.getValue();
    }

    private static Map<String, Object> data(Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("switch", "T3");
        m.put("setting", "autoSubmitRevisedVersions");
        m.put("value", value);
        return m;
    }

    @Test
    void theChangeLandsInBeforeAndAfterData() {
        service.record("ws", "p", "u", "workspace.setting_changed", "WorkspaceSettings", "ws", data(false), data(true));

        AuditLog row = saved();
        assertEquals("workspace.setting_changed", row.getAction());
        assertEquals("{\"switch\":\"T3\",\"setting\":\"autoSubmitRevisedVersions\",\"value\":false}", row.getBeforeData());
        assertEquals("{\"switch\":\"T3\",\"setting\":\"autoSubmitRevisedVersions\",\"value\":true}", row.getAfterData());
    }

    @Test
    void theMcpMarkersAreMergedIntoTheCallersAfterData() {
        MDC.put("via", "mcp");
        MDC.put("mcpTokenId", "tok1");

        service.record("ws", "p", "u", "workspace.setting_changed", "WorkspaceSettings", "ws", data(false), data(true));

        assertEquals("{\"switch\":\"T3\",\"setting\":\"autoSubmitRevisedVersions\",\"value\":true,"
                + "\"via\":\"mcp\",\"mcpTokenId\":\"tok1\"}", saved().getAfterData());
    }

    @Test
    void theSixArgumentFormStillWritesNoChangeData() {
        service.record("ws", "p", "u", "workspace.updated", "Workspace", "ws");

        AuditLog row = saved();
        assertNull(row.getBeforeData());
        assertNull(row.getAfterData());
    }
}
