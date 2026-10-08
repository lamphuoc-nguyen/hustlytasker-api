package xyz.hustlytasker.tenant.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.tenant.service.WorkspaceService;

@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceHardDeleteScheduler {

    /** OC E1 (H2) — tên khoá {@code ScheduledJobLock}: hai instance cùng nổ 03:00 thì chỉ một instance xoá. */
    public static final String LOCK_HARD_DELETE = "tenant.workspace-hard-delete";

    private final WorkspaceService workspaceService;
    private final ScheduledJobLock jobLock;

    // F2: quét hàng ngày lúc 03:00, xoá cứng Workspace đã hết cửa sổ khôi phục 30 ngày.
    @Scheduled(cron = "0 0 3 * * *")
    public void hardDeleteExpiredWorkspaces() {
        jobLock.runExclusive(LOCK_HARD_DELETE, () -> {
            int deletedCount = workspaceService.hardDeleteExpiredWorkspaces();
            if (deletedCount > 0) {
                log.info("Workspace hard-delete job: {} workspace(s) permanently deleted", deletedCount);
            }
        });
    }
}
