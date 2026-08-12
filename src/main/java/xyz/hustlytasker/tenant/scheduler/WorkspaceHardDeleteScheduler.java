package xyz.hustlytasker.tenant.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.tenant.service.WorkspaceService;

@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceHardDeleteScheduler {

    private final WorkspaceService workspaceService;

    // F2: quét hàng ngày lúc 03:00, xoá cứng Workspace đã hết cửa sổ khôi phục 30 ngày.
    @Scheduled(cron = "0 0 3 * * *")
    public void hardDeleteExpiredWorkspaces() {
        int deletedCount = workspaceService.hardDeleteExpiredWorkspaces();
        if (deletedCount > 0) {
            log.info("Workspace hard-delete job: {} workspace(s) permanently deleted", deletedCount);
        }
    }
}
