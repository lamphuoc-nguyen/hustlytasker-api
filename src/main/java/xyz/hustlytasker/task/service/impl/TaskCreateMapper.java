package xyz.hustlytasker.task.service.impl;

import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.task.dto.request.BulkTaskLinks;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.util.TaskProfitCalculator;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskWageFigure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.function.Supplier;

/**
 * QA VQ-16 (catalogue [ADD-02], [ADD-11]) — the ONE mapping from a create request to a new {@link Task}, for
 * {@code POST /workspaces/{ws}/tasks} ({@link CreateTaskRequest}) and every row of {@code POST /workspaces/{ws}/tasks/batch}
 * ({@link CreateTaskBatchRequest.Row}). The wizard used to lose different fields on each path (the Manager everywhere, notes
 * and links on a batch) because each path had its own field list; both now read {@link Fields} and build here.
 *
 * <p>Checks (client, Manager, editor, amounts) stay in {@code TaskServiceImpl}: they answer differently per path (an
 * exception for one task, a skipped row or a whole-batch refusal for a batch). This class only maps what passed them.
 *
 * <p>Two invariants hold here for every create path (single, batch, folder scan, client request, MCP): the task always has a
 * Manager when one can be named — the picked one, else the creator ([ADD-11] a) — and the Delivery folder
 * ({@code fileLink}) is empty: it is where the editor delivers later, never something the creator types ([ADD-02] b).
 * Payroll period round A adds a third: the task is born in a payroll period — the one picked, else the workspace's newest
 * OPEN period — or, when none is open, without one (KE-HOACH-KY-LUONG §4.4).
 */
final class TaskCreateMapper {

    private TaskCreateMapper() {
    }

    /** What a create request carries — the single request and a batch row alike. */
    record Fields(String title, Integer clientId, String assigneeId, String managerId, LocalDateTime deadline, String type,
                  TaskKind kind, BigDecimal value, BigDecimal jobPriceUSD, BigDecimal wageVND, BigDecimal exchangeRate,
                  String references, String resources, BulkTaskLinks links, String notesVi, String notesEn,
                  String collectFilesLink, String payrollPeriodId, String projectFolderId, Object propertySet, java.util.List<xyz.hustlytasker.task.resource.TaskResourceService.Input> resourceItems) {

        static Fields of(CreateTaskRequest r) {
            return new Fields(r.getTitle(), r.getClientId(), r.getAssigneeId(), r.getManagerId(), r.getDeadline(),
                    r.getType(), r.getKind(), r.getValue(), r.getJobPriceUSD(), r.getWageVND(), r.getExchangeRate(),
                    r.getReferences(), r.getResources(), r.getLinks(), r.getNotesVi(), r.getNotesEn(),
                    r.getCollectFilesLink(), r.getPayrollPeriodId(), r.getProjectFolderId(), r.getPropertySet(), r.getResourceItems());
        }

        static Fields of(CreateTaskBatchRequest.Row r) {
            return new Fields(r.getTitle(), r.getClientId(), r.getAssigneeId(), r.getManagerId(), r.getDeadline(),
                    r.getType(), r.getKind(), r.getValue(), r.getJobPriceUSD(), r.getWageVND(), r.getExchangeRate(),
                    r.getReferences(), r.getResources(), r.getLinks(), r.getNotesVi(), r.getNotesEn(),
                    r.getCollectFilesLink(), r.getPayrollPeriodId(), r.getProjectFolderId(), r.getPropertySet(), r.getResourceItems());
        }

        /** The picked Manager; absent or blank = none. */
        String pickedManagerId() {
            return managerId == null || managerId.isBlank() ? null : managerId.trim();
        }

        /** The payroll period the request names; absent or blank = the default (the workspace's newest OPEN period). */
        String pickedPeriodId() {
            return payrollPeriodId == null || payrollPeriodId.isBlank() ? null : payrollPeriodId.trim();
        }

        /** Video review R1 (V08): the project subfolder the request names; absent or blank = the project's top level. */
        String pickedProjectFolderId() {
            return projectFolderId == null || projectFolderId.isBlank() ? null : projectFolderId.trim();
        }
    }

    /**
     * The new task, before it is saved. {@code creatorAsManager} is the Manager when none was picked — the creator, when they
     * may be one, else null (the caller decides: {@code TaskManagerResolver.canBeManager}). {@code usdRate} is read only when
     * the request names no rate (FxRateService, the one source of rates); {@code defaultPeriodId} likewise only when the request
     * names no payroll period — the workspace's newest OPEN period, or null when none is open (the task then has none and
     * shows under "Tasks without a period"). A period the request names was checked by the caller (OPEN, same workspace).
     * {@code now} stamps {@code claimedAt} when the task is created with an editor.
     */
    static Task.TaskBuilder toTask(Fields f, String callerUserId, String creatorAsManager, String workspaceId,
                                   String profileId, Supplier<BigDecimal> usdRate, Supplier<String> defaultPeriodId,
                                   LocalDateTime now) {
        BigDecimal jobPriceUSD = f.jobPriceUSD() != null ? f.jobPriceUSD() : BigDecimal.ZERO;
        // HustlyTasker's rule: `value` IS the editor's pay (payroll counts it). A caller that sends only wageVND — the
        // create-task wizard — used to leave value at 0, and the editor's pay out of payroll. QA R3 VQ-05: and one that sent
        // only value (MCP create_task, the API) left wageVND — what profit and the list read — at 0. One wage figure now:
        // either field sets both, both must agree (1601; batch rows are checked before anything is written).
        BigDecimal wage = TaskWageFigure.of(f.value(), f.wageVND());
        BigDecimal wageVND = wage != null ? wage : BigDecimal.ZERO;
        BigDecimal value = wageVND;
        // No caller-side rate any more: the wizard's fixed 26078 and the server's fixed 25300 disagreed.
        BigDecimal exchangeRate = f.exchangeRate() != null ? f.exchangeRate() : usdRate.get();
        BulkTaskLinks links = f.links();
        Task.TaskBuilder builder = Task.builder()
                .title(f.title().trim())
                .clientId(f.clientId())
                .assigneeId(f.assigneeId())
                // Its own column (V76): no assignment CAS ever touches it — the assigner below is another thing. [ADD-11] a:
                // nothing picked = the creator.
                .managerId(f.pickedManagerId() != null ? f.pickedManagerId() : creatorAsManager)
                .deadline(f.deadline())
                .type(f.type() != null ? f.type() : "Short form")
                .kind(f.kind() != null ? f.kind() : TaskKind.MEDIA)
                .value(value)
                .jobPriceUSD(jobPriceUSD)
                .wageVND(wageVND)
                .exchangeRate(exchangeRate)
                .clientCurrency(BillingCurrency.USD.name())
                .clientPrice(jobPriceUSD)
                .editorCurrency(BillingCurrency.VND.name())
                .editorAmount(wageVND)
                .profitVND(TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, wageVND, value))
                // The links, packed by the bulk route's own merge (one owner of the format), over whatever packed string
                // the request also sent — written in the create's transaction, so no task exists without them.
                .references(links != null && links.touchesReferences()
                        ? packed(f.references(), links.mergeIntoReferences(f.references()))
                        : f.references())
                .resources(links != null && links.touchesResources()
                        ? packed(f.resources(), links.mergeIntoResources(f.resources()))
                        : f.resources())
                .notesVi(f.notesVi())
                .notesEn(f.notesEn())
                // [ADD-02] b: no fileLink — the Delivery folder stays empty at creation on every path.
                .collectFilesLink(f.collectFilesLink())
                .workspaceId(workspaceId)
                .profileId(profileId)
                // Payroll period round A (§4.4): written here, at INSERT, on every create path (Task.payrollPeriodId is
                // updatable=false — only this and TaskRepository's period CAS write it).
                .payrollPeriodId(f.pickedPeriodId() != null ? f.pickedPeriodId() : defaultPeriodId.get())
                // Video review R1 (V08): filed at INSERT — no task of a subfolder ever exists at the project's top level, even
                // for a moment. The caller checked the folder (same workspace, same project as clientId).
                .projectFolderId(f.pickedProjectFolderId())
                .isArchived(false)
                .claimSource(ClaimSource.ADMIN)
                .version(0);

        // C4: status khởi tạo suy từ assignee qua đúng một helper dùng chung (B1/B2/C1/C2/D1) — và set
        // tường minh, không dựa vào DB default 'Đang thực hiện' (Phát hiện #3, checklist §2).
        builder.status(TaskStatusCatalog.statusForAssignee(f.assigneeId()));
        if (f.assigneeId() != null) {
            builder.claimedAt(now);
            builder.assignedById(callerUserId);
        }
        return builder;
    }

    /** Links that were all blank pack to "" — keep "nothing" as null when nothing was there before either. */
    private static String packed(String original, String merged) {
        return merged.isEmpty() && original == null ? null : merged;
    }
}
