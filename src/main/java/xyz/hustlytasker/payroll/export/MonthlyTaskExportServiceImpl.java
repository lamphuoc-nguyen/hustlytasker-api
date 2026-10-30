package xyz.hustlytasker.payroll.export;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.constant.AppConstants;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.entity.Project;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.payroll.export.MonthlyTaskWorkbookWriter.Export;
import xyz.hustlytasker.payroll.export.MonthlyTaskWorkbookWriter.Row;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.ReportScope;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * BG5 — xem {@link MonthlyTaskExportService}. Luồng lọc tháng chép đúng hệ cũ: deadline trong tháng (múi VN) → rỗng thì
 * {@code createdAt} trong tháng → rỗng thì <b>toàn bộ workspace</b> (BG-11: sheet Summary in {@code Filter Basis} để người
 * đọc biết mình đang cầm gì).
 *
 * <p><b>Round B (plan §4.6, 2026-10-13):</b> luồng tháng ở trên chỉ còn cho {@code month} tường minh (một bản phát hành). Mặc
 * định là kỳ lương ({@code periodId} hoặc kỳ mặc định): mọi task của kỳ, {@code Filter Basis = payroll-period}; workspace chưa
 * có kỳ / {@code periodId=all}: mọi task, {@code Filter Basis = workspace}.
 *
 * <p><b>Múi giờ:</b> prod chạy {@code TZ=UTC} (docker-compose) và {@code Clock.systemDefaultZone()} ⇒ mọi {@code LocalDateTime}
 * trong DB là UTC (đúng như Prisma của hệ cũ) — since V108 the task deadline too. Tháng và chuỗi hiển thị đổi sang múi của
 * NGƯỜI XUẤT ({@code User.timeZone}, {@code Asia/Ho_Chi_Minh} khi chưa đặt — như hệ cũ), named in the headers.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonthlyTaskExportServiceImpl implements MonthlyTaskExportService {

    /** D-BG-13 — trần mềm; Neon toàn hệ thống 1311 task (AF G1), một workspace vượt 20 000 là bất thường, không phải nhu cầu. */
    static final int MAX_ROWS = 20_000;
    static final String FEATURE = "PAYROLL_EXPORT";
    static final String AUDIT_ACTION = "task.exported";

    private static final ZoneId VN = ZoneId.of(AppConstants.TIME_ZONE_DEFAULT);
    private static final DateTimeFormatter VN_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    // Round B: the month read from the workspace name ("Tháng 9/2026", MONTH_IN_NAME) is gone — a workspace is no longer a
    // month (plan §2.7); with no parameter the export takes the default payroll period.
    private static final Pattern FILENAME_FORBIDDEN = Pattern.compile("[\\\\/:*?\"<>|]");

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;
    private final TaskRepository taskRepository;
    private final ClientRepository clientRepository;
    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final AgencyBrandService agencyBrandService;
    /** Round B (plan §4.6): the period to export when none / an id is named — {@link PayrollPeriodQuery#reportScope}. */
    private final PayrollPeriodQuery payrollPeriodQuery;
    /** Video review R2: the money gate of the export (task::scope). */
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    @Override
    @Transactional(readOnly = true)
    public ExportFile exportMonthlyTasks(String userId, String workspaceId, String periodId, YearMonth month) {
        // Thứ tự guard giống mọi đường payroll: quyền workspace TRƯỚC khi nạp bất cứ gì; rồi cổng gói (1272).
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §3.2): the workbook carries client prices, wages and profit — VIEW_MONEY over the whole
        // workspace, else 1615 (Workspace ADMIN stays the base guard above).
        viewScopeResolver.requireWorkspaceMoney(userId, workspaceId);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        String profileId = workspace.getProfileId();
        if (profileId != null) {
            entitlementsService.requireFeature(profileId, FEATURE);
        }
        if (month != null && periodId != null && !periodId.isBlank()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "periodId và month không đi cùng nhau — chọn một");
        }

        // V108 (deadline time zones): every time in the workbook is written in the REQUESTER's zone (User.timeZone, Vietnam
        // when unset), named in the headers ("Deadline (Europe/London)"; "(VN)" for Vietnam, as before).
        ZoneId zone = requesterZone(userId);
        Export export;
        String fileName;
        if (month != null) {
            // Deprecated for one release (round B): the legacy month filter, read in the requester's zone.
            export = monthExport(userId, workspace, month, zone);
            fileName = fileName(workspace.getName(), month.toString());
        } else {
            // Round B: after the access check and the plan gate — a stranger gets 1103, never 1603.
            ReportScope scope = payrollPeriodQuery.reportScope(workspaceId, periodId);
            export = periodExport(userId, workspace, scope, zone);
            fileName = fileName(workspace.getName(), scope.wholeWorkspace() ? "all-tasks" : scope.periodName());
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            MonthlyTaskWorkbookWriter.write(export, out);
        } catch (IOException e) {
            throw new UncheckedIOException("BG5: không dựng được workbook cho workspace " + workspaceId, e);
        }
        auditLogService.record(workspaceId, profileId, userId, AUDIT_ACTION, "Workspace", workspaceId);
        log.info("BG5 export: workspace={} month={} period={} basis={} rows={} by={}", workspaceId, export.month(),
                export.period() == null ? null : export.period().id(), export.filterBasis(), export.rows().size(), userId);
        return new ExportFile(fileName, out.toByteArray());
    }

    /** The legacy month flow (deadline in the month, VN time → createdAt → the whole workspace), kept one release. */
    private Export monthExport(String userId, Workspace workspace, YearMonth target, ZoneId zone) {
        List<Task> all = sorted(taskRepository.findByWorkspaceId(workspace.getId()));
        List<Task> byDeadline = all.stream().filter(t -> inMonth(t.getDeadline(), target, zone)).toList();
        List<Task> byCreatedAt = all.stream().filter(t -> inMonth(t.getCreatedAt(), target, zone)).toList();
        List<Task> selected;
        String filterBasis;
        if (!byDeadline.isEmpty()) {
            selected = byDeadline;
            filterBasis = "deadline";
        } else if (!byCreatedAt.isEmpty()) {
            selected = byCreatedAt;
            filterBasis = "createdAt-fallback";
        } else {
            selected = all;
            filterBasis = "workspace-fallback";
        }
        return new Export(workspace.getName(), workspace.getId(), workspace.getProfileId(), target, null, filterBasis,
                at(nowUtc(), zone), exporterLabel(userId), byDeadline.size(), byCreatedAt.size(), rows(selected, zone),
                whiteLabelName(workspace.getProfileId()), zoneLabel(zone));
    }

    /**
     * Round B: every task of the period (archived and cancelled included — a backup), or of the whole workspace when the
     * scope has no period. Summary: {@code Filter Basis} = {@code payroll-period} / {@code workspace}.
     */
    private Export periodExport(String userId, Workspace workspace, ReportScope scope, ZoneId zone) {
        List<Task> selected = sorted(scope.wholeWorkspace()
                ? taskRepository.findByWorkspaceId(workspace.getId())
                : taskRepository.findByWorkspaceIdAndPayrollPeriodId(workspace.getId(), scope.periodId()));
        Export.Period period = scope.wholeWorkspace() ? null
                : new Export.Period(scope.periodId(), scope.periodName(), scope.periodStatusName());
        return new Export(workspace.getName(), workspace.getId(), workspace.getProfileId(), null, period,
                scope.wholeWorkspace() ? "workspace" : "payroll-period", at(nowUtc(), zone), exporterLabel(userId),
                0, 0, rows(selected, zone), whiteLabelName(workspace.getProfileId()), zoneLabel(zone));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    /** Deadline then creation, nulls last (the legacy order); D-BG-13 soft cap on what one export loads. */
    private static List<Task> sorted(List<Task> tasks) {
        if (tasks.size() > MAX_ROWS) {
            throw new AppException(ErrorCode.EXPORT_TOO_LARGE);
        }
        return tasks.stream()
                .sorted(Comparator.comparing(Task::getDeadline, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Task::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    private List<Row> rows(List<Task> selected, ZoneId zone) {
        Lookups lookups = load(selected);
        return selected.stream().map(t -> toRow(t, lookups, zone)).toList();
    }

    /** V108 — the requester's zone (User.timeZone), Vietnam when unset or unknown. */
    private ZoneId requesterZone(String userId) {
        String id = userRepository.findById(userId).map(User::getTimeZone).orElse(null);
        return TaskDeadlines.zoneOr(id, VN);
    }

    /** "VN" for Vietnam (the legacy label), else the IANA id. */
    static String zoneLabel(ZoneId zone) {
        return VN.equals(zone) ? MonthlyTaskWorkbookWriter.VN_LABEL : zone.getId();
    }

    /** The UTC wall time now — the frame of every stored moment (the bean clock follows the JVM zone). */
    private LocalDateTime nowUtc() {
        return LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
    }

    /**
     * V108 — a task's deadline for the sheet: an all-day one as its date only (the date it was set for, in its own zone), a
     * timed one as its moment in the requester's zone.
     */
    static String deadline(Task t, ZoneId zone) {
        TaskDeadlines.Value value = TaskDeadlines.Value.of(t);
        if (value == null) {
            return "";
        }
        return value.allDay() ? DATE_FORMAT.format(value.date()) : at(value.utc(), zone);
    }

    private String exporterLabel(String userId) {
        User exporter = userRepository.findById(userId).orElse(null);
        return exporter == null ? userId : firstNonBlank(exporter.getUsername(), exporter.getEmail(), userId);
    }

    /**
     * {@code utc} là LocalDateTime lưu UTC; so tháng theo múi {@code zone} (the requester's; Vietnam = the legacy
     * {@code matchesVietnamMonth}). V108: a deadline is a UTC moment too (before V108 it was Vietnam wall time, read here as
     * UTC — 7 hours late).
     */
    static boolean inMonth(LocalDateTime utc, YearMonth target, ZoneId zone) {
        if (utc == null) {
            return false;
        }
        ZonedDateTime local = utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone);
        return YearMonth.from(local).equals(target);
    }

    static boolean inMonth(LocalDateTime utc, YearMonth target) {
        return inMonth(utc, target, VN);
    }

    static String at(LocalDateTime utc, ZoneId zone) {
        return utc == null ? "" : utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).format(VN_FORMAT);
    }

    static String vn(LocalDateTime utc) {
        return at(utc, VN);
    }

    /**
     * D-BG-12: {@code {workspace}_{label}_backup.xlsx} — label = {@code YYYY-MM} (month), the period's name (round B) or
     * {@code all-tasks}; ký tự cấm → "-", khoảng trắng → "_" (đúng {@code sanitizeFilename}) on both parts.
     */
    static String fileName(String workspaceName, String label) {
        return safe(workspaceName, "workspace") + "_" + safe(label, "period") + "_backup.xlsx";
    }

    private static String safe(String part, String fallback) {
        String safe = FILENAME_FORBIDDEN.matcher(part == null ? fallback : part).replaceAll("-")
                .replaceAll("\\s+", "_").trim();
        return safe.isBlank() ? fallback : safe;
    }

    private record Lookups(Map<Integer, Client> clients, Map<Integer, Project> projects, Map<String, User> users) {
    }

    /** Nạp Client (cả cha), Project, User một lượt mỗi loại — không N+1 trên vài nghìn task. */
    private Lookups load(List<Task> tasks) {
        Set<Integer> clientIds = tasks.stream().map(Task::getClientId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Integer, Client> clients = new HashMap<>();
        if (!clientIds.isEmpty()) {
            clientRepository.findAllById(clientIds).forEach(c -> clients.put(c.getId(), c));
            Set<Integer> parentIds = clients.values().stream().map(Client::getParentId)
                    .filter(Objects::nonNull).filter(id -> !clients.containsKey(id)).collect(Collectors.toSet());
            if (!parentIds.isEmpty()) {
                clientRepository.findAllById(parentIds).forEach(c -> clients.put(c.getId(), c));
            }
        }
        Set<Integer> projectIds = tasks.stream().map(Task::getProjectId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Integer, Project> projects = projectIds.isEmpty() ? Map.of()
                : projectRepository.findAllById(projectIds).stream().collect(Collectors.toMap(Project::getId, Function.identity()));
        Set<String> userIds = tasks.stream().map(Task::getAssigneeId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<String, User> users = userIds.isEmpty() ? Map.of()
                : userRepository.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        return new Lookups(clients, projects, users);
    }

    private static Row toRow(Task t, Lookups l, ZoneId zone) {
        Client client = t.getClientId() == null ? null : l.clients().get(t.getClientId());
        Client parent = client == null || client.getParentId() == null ? null : l.clients().get(client.getParentId());
        String clientPath = client == null ? ""
                : parent == null ? client.getName() : parent.getName() + " --> " + client.getName();
        Project project = t.getProjectId() == null ? null : l.projects().get(t.getProjectId());
        User assignee = t.getAssigneeId() == null ? null : l.users().get(t.getAssigneeId());
        String assigneeLabel = assignee == null ? ""
                : assignee.getNickname() == null || assignee.getNickname().isBlank() ? assignee.getUsername()
                : assignee.getUsername() + " (" + assignee.getNickname() + ")";
        return new Row(t.getId(), t.getTitle(), clientPath, project == null ? "" : project.getName(), assigneeLabel,
                t.getStatus(), t.getType(), deadline(t, zone), Boolean.TRUE.equals(t.getIsArchived()),
                t.getWageVND(), t.getJobPriceUSD(), t.getValue(), at(t.getCreatedAt(), zone), at(t.getUpdatedAt(), zone));
    }

    /** OC F1 (BG6, D-OC-6): tên agency khi được white-label (luật D-OC-2), còn lại {@code null} ⇒ file như trước. */
    private String whiteLabelName(String profileId) {
        AgencyBrand brand = agencyBrandService.forProfile(profileId);
        return brand.whiteLabel() && brand.agencyName() != null && !brand.agencyName().isBlank()
                ? brand.agencyName().trim() : null;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }
}
