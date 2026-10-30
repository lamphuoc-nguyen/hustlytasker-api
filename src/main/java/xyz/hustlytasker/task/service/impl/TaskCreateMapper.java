package xyz.hustlytasker.task.service.impl;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.task.dto.request.BulkTaskLinks;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.util.TaskPricingConversion;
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
 * exception for one task, a skipped row or a whole-batch refusal for a batch). This class only maps what passed them — plus
 * {@link #pricingRefusal}, the pure pricing rule both paths ask and answer in their own way.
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

    /**
     * Bulk-create currency: a request prices a task one way — the currency fields ({@code clientCurrency}, {@code clientPrice},
     * {@code editorCurrency}, {@code editorAmount}) or the dollar/dong ones ({@code jobPriceUSD}, {@code wageVND},
     * {@code value}, {@code exchangeRate}) — never both: one sent with the other means two different prices, and dropping
     * either without saying so would store a price nobody intended. The single path answers 400 with this text; a batch row
     * is refused (1134) or skipped with it.
     */
    static final String MIXED_PRICING = "Gửi giá theo một kiểu: clientCurrency/clientPrice/editorCurrency/editorAmount "
            + "hoặc jobPriceUSD/wageVND/value/exchangeRate, không gửi cả hai";

    /** What a create request carries — the single request and a batch row alike. */
    record Fields(String title, Integer clientId, String assigneeId, String managerId, TaskDeadlines.Value deadline, String type,
                  TaskKind kind, BigDecimal value, BigDecimal jobPriceUSD, BigDecimal wageVND, BigDecimal exchangeRate,
                  String references, String resources, BulkTaskLinks links, String notesVi, String notesEn,
                  String collectFilesLink, String payrollPeriodId, String projectFolderId, Object propertySet, java.util.List<xyz.hustlytasker.task.resource.TaskResourceService.Input> resourceItems,
                  String clientCurrency, BigDecimal clientPrice, String editorCurrency, BigDecimal editorAmount) {

        /**
         * V108: the deadline is read here ({@link TaskDeadlines#parse}, 400 on a malformed one); {@code callerZone} is the
         * zone of a deadline sent with an offset or as a date but without {@code deadlineTimeZone} — the caller's own.
         */
        static Fields of(CreateTaskRequest r, java.time.ZoneId callerZone) {
            return new Fields(r.getTitle(), r.getClientId(), r.getAssigneeId(), r.getManagerId(),
                    TaskDeadlines.parse(r.getDeadline(), r.getDeadlineDate(), r.getDeadlineAllDay(), r.getDeadlineTimeZone(),
                            callerZone),
                    r.getType(), r.getKind(), r.getValue(), r.getJobPriceUSD(), r.getWageVND(), r.getExchangeRate(),
                    r.getReferences(), r.getResources(), r.getLinks(), r.getNotesVi(), r.getNotesEn(),
                    r.getCollectFilesLink(), r.getPayrollPeriodId(), r.getProjectFolderId(), r.getPropertySet(), r.getResourceItems(),
                    r.getClientCurrency(), r.getClientPrice(), r.getEditorCurrency(), r.getEditorAmount());
        }

        static Fields of(CreateTaskBatchRequest.Row r, java.time.ZoneId callerZone) {
            return new Fields(r.getTitle(), r.getClientId(), r.getAssigneeId(), r.getManagerId(),
                    TaskDeadlines.parse(r.getDeadline(), r.getDeadlineDate(), r.getDeadlineAllDay(), r.getDeadlineTimeZone(),
                            callerZone),
                    r.getType(), r.getKind(), r.getValue(), r.getJobPriceUSD(), r.getWageVND(), r.getExchangeRate(),
                    r.getReferences(), r.getResources(), r.getLinks(), r.getNotesVi(), r.getNotesEn(),
                    r.getCollectFilesLink(), r.getPayrollPeriodId(), r.getProjectFolderId(), r.getPropertySet(), r.getResourceItems(),
                    r.getClientCurrency(), r.getClientPrice(), r.getEditorCurrency(), r.getEditorAmount());
        }

        /** The request prices the task in currencies (any of the four currency fields sent). */
        boolean namesCurrencyPricing() {
            return clientCurrency != null || clientPrice != null || editorCurrency != null || editorAmount != null;
        }

        /** The request prices the task the dollar/dong way (any of the four old money fields sent). */
        boolean namesDollarDongPricing() {
            return value != null || jobPriceUSD != null || wageVND != null || exchangeRate != null;
        }

        /** Both ways at once — refused ({@link #MIXED_PRICING}). */
        boolean mixesPricing() {
            return namesCurrencyPricing() && namesDollarDongPricing();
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
     * Why a batch row's pricing cannot be applied, or null. The single request gets the same rules from its annotations
     * ({@code @DecimalMin}/{@code @Digits} on {@code clientPrice}/{@code editorAmount}, 400) and from the create itself
     * ({@link #MIXED_PRICING} as 400, an unknown currency as 1511); a batch row has no money annotations so that
     * {@code skipInvalid} can skip it (F04-11), and the currency reason is {@code TASK_CURRENCY_UNSUPPORTED}'s own message,
     * which the batch answers as 1511.
     */
    static String pricingRefusal(Fields f) {
        if (f.mixesPricing()) {
            return MIXED_PRICING;
        }
        String amount = amountRefusal("clientPrice", f.clientPrice());
        if (amount == null) {
            amount = amountRefusal("editorAmount", f.editorAmount());
        }
        if (amount != null) {
            return amount;
        }
        if ((f.clientCurrency() != null && BillingCurrency.of(f.clientCurrency()).isEmpty())
                || (f.editorCurrency() != null && BillingCurrency.of(f.editorCurrency()).isEmpty())) {
            return ErrorCode.TASK_CURRENCY_UNSUPPORTED.getMessage();
        }
        return null;
    }

    /**
     * The single request's {@code @DecimalMin("0")} and {@code @Digits(integer = 15, fraction = 2)}, for a batch row: not
     * negative, at most 15 integer digits and at most 2 decimals once trailing zeros are dropped (1.50 is 1.5).
     */
    private static String amountRefusal(String field, BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        if (amount.signum() < 0) {
            return field + " không được âm";
        }
        BigDecimal stripped = amount.stripTrailingZeros();
        int integerDigits = stripped.precision() - stripped.scale();
        int fractionDigits = Math.max(stripped.scale(), 0);
        if (integerDigits > 15 || fractionDigits > 2) {
            return field + " tối đa 15 chữ số phần nguyên và 2 chữ số thập phân";
        }
        return null;
    }

    /**
     * The new task, before it is saved. {@code creatorAsManager} is the Manager when none was picked — the creator, when they
     * may be one, else null (the caller decides: {@code TaskManagerResolver.canBeManager}). {@code usdRate} is read only when
     * the request names no rate (FxRateService, the one source of rates); {@code defaultPeriodId} likewise only when the request
     * names no payroll period — the workspace's newest OPEN period, or null when none is open (the task then has none and
     * shows under "Tasks without a period"). A period the request names was checked by the caller (OPEN, same workspace).
     * {@code now} stamps {@code claimedAt} when the task is created with an editor.
     *
     * <p>Bulk-create currency: a request that names currencies ({@link Fields#namesCurrencyPricing}) is priced by
     * {@link TaskPricingConversion} — what the Pricing cell writes for the same agreement on a fresh task — at
     * {@code rates} (read at most once; the caller's own table, so a batch shares one rate). A request that names none takes
     * the dollar/dong path below, unchanged. Mixing the two was refused by the caller ({@link #MIXED_PRICING}); refused here
     * too, so no caller can drop one of two prices without saying so.
     */
    static Task.TaskBuilder toTask(Fields f, String callerUserId, String creatorAsManager, String workspaceId,
                                   String profileId, Supplier<BigDecimal> usdRate, Supplier<FxRates> rates,
                                   Supplier<String> defaultPeriodId, LocalDateTime now) {
        if (f.mixesPricing()) {
            throw new AppException(ErrorCode.BAD_REQUEST, MIXED_PRICING);
        }
        BulkTaskLinks links = f.links();
        Task.TaskBuilder builder = Task.builder()
                .title(f.title().trim())
                .clientId(f.clientId())
                .assigneeId(f.assigneeId())
                // Its own column (V76): no assignment CAS ever touches it — the assigner below is another thing. [ADD-11] a:
                // nothing picked = the creator.
                .managerId(f.pickedManagerId() != null ? f.pickedManagerId() : creatorAsManager)
                .deadline(f.deadline() == null ? null : f.deadline().utc())
                .deadlineAllDay(f.deadline() != null && f.deadline().allDay())
                .deadlineTimeZone(f.deadline() == null ? null : f.deadline().timeZone())
                .type(f.type() != null ? f.type() : "Short form")
                .kind(f.kind() != null ? f.kind() : TaskKind.MEDIA);
        if (f.namesCurrencyPricing()) {
            // Absent currency/amount = what a fresh task holds (USD 0 / VND 0); an unknown code = 1511.
            TaskPricingConversion.Stored s = TaskPricingConversion.convert(TaskPricingConversion.agreement(
                    f.clientCurrency(), f.clientPrice(), f.editorCurrency(), f.editorAmount(), "USD", null, "VND", null),
                    null, rates);
            builder.value(s.editorVND())
                    .wageVND(s.editorVND())
                    .jobPriceUSD(s.jobPriceUSD())
                    .exchangeRate(s.exchangeRate())
                    .clientCurrency(s.clientCurrency().name())
                    .clientPrice(s.clientPrice())
                    .editorCurrency(s.editorCurrency().name())
                    .editorAmount(s.editorAmount())
                    .profitVND(s.profitVND());
        } else {
            BigDecimal jobPriceUSD = f.jobPriceUSD() != null ? f.jobPriceUSD() : BigDecimal.ZERO;
            // HustlyTasker's rule: `value` IS the editor's pay (payroll counts it). A caller that sends only wageVND — the
            // create-task wizard — used to leave value at 0, and the editor's pay out of payroll. QA R3 VQ-05: and one that
            // sent only value (MCP create_task, the API) left wageVND — what profit and the list read — at 0. One wage figure
            // now: either field sets both, both must agree (1601; batch rows are checked before anything is written).
            BigDecimal wage = TaskWageFigure.of(f.value(), f.wageVND());
            BigDecimal wageVND = wage != null ? wage : BigDecimal.ZERO;
            BigDecimal value = wageVND;
            // No caller-side rate any more: the wizard's fixed 26078 and the server's fixed 25300 disagreed.
            BigDecimal exchangeRate = f.exchangeRate() != null ? f.exchangeRate() : usdRate.get();
            builder.value(value)
                    .jobPriceUSD(jobPriceUSD)
                    .wageVND(wageVND)
                    .exchangeRate(exchangeRate)
                    .clientCurrency(BillingCurrency.USD.name())
                    .clientPrice(jobPriceUSD)
                    .editorCurrency(BillingCurrency.VND.name())
                    .editorAmount(wageVND)
                    .profitVND(TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, wageVND, value));
        }
        builder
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
