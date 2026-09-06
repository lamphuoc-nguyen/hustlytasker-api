package xyz.hustlytasker.availability.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.availability.dto.response.AvailabilityWeekResponse;
import xyz.hustlytasker.availability.repository.DailyAvailabilityRepository;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
import xyz.hustlytasker.availability.repository.ScheduleRuleRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.LocalDateTime;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AvailabilityServiceImplTest {

    @Mock
    private ScheduleRuleRepository scheduleRuleRepository;
    @Mock
    private ScheduleExceptionRepository scheduleExceptionRepository;
    @Mock
    private DailyAvailabilityRepository dailyAvailabilityRepository;
    @Mock
    private WorkspaceAccessService workspaceAccessService;

    @InjectMocks
    private AvailabilityServiceImpl availabilityService;

    private final String workspaceId = "ws1";
    private final String userId = "user1";
    private final LocalDateTime start = LocalDateTime.now();
    private final LocalDateTime end = LocalDateTime.now().plusDays(7);

    @BeforeEach
    void setUp() {
    }

    @Test
    void getMyAvailabilityWeek_verifiesMemberAccessAndReturnsData() {
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(Collections.emptyList());
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, start, end))
            .thenReturn(Collections.emptyList());
        when(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, start, end))
            .thenReturn(Collections.emptyList());

        AvailabilityWeekResponse response = availabilityService.getMyAvailabilityWeek(workspaceId, userId, start, end);

        verify(workspaceAccessService).verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertNotNull(response);
    }

    @Test
    void getAdminAvailabilityWeek_verifiesAdminAccessAndReturnsData() {
        when(scheduleRuleRepository.findByWorkspaceId(workspaceId))
            .thenReturn(Collections.emptyList());
        when(scheduleExceptionRepository.findByWorkspaceIdAndDateBetween(workspaceId, start, end))
            .thenReturn(Collections.emptyList());
        when(dailyAvailabilityRepository.findByWorkspaceIdAndDateBetween(workspaceId, start, end))
            .thenReturn(Collections.emptyList());

        AvailabilityWeekResponse response = availabilityService.getAdminAvailabilityWeek(workspaceId, userId, start, end);

        verify(workspaceAccessService).verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        assertNotNull(response);
    }
}
