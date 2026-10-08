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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * BG5 — xem {@link MonthlyTaskExportService}. Luồng lọc tháng chép đúng hệ cũ: deadline trong tháng (múi VN) → rỗng thì
 * {@code createdAt} trong tháng → rỗng thì <b>toàn bộ workspace</b> (BG-11: sheet Summary in {@code Filter Basis} để người
 * đọc biết mình đang cầm gì).
 *
 * <p><b>Múi giờ:</b> prod chạy {@code TZ=UTC} (docker-compose) và {@code Clock.systemDefaultZone()} ⇒ mọi {@code LocalDateTime}
 * trong DB là UTC (đúng như Prisma của hệ cũ). Tháng và chuỗi hiển thị đổi sang {@code Asia/Ho_Chi_Minh} như hệ cũ.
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
    /** Hệ cũ: {@code /(\d{1,2})\s*\/\s*(\d{4})/} trên tên workspace, vd "Tháng 9/2026". */
    private static final Pattern MONTH_IN_NAME = Pattern.compile("(\\d{1,2})\\s*/\\s*(\\d{4})");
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

    @Override
    @Transactional(readOnly = true)
    public ExportFile exportMonthlyTasks(String userId, String workspaceId, YearMonth month) {
        // Thứ tự guard giống mọi đường payroll: quyền workspace TRƯỚC khi nạp bất cứ gì; rồi cổng gói (1272).
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        String profileId = workspace.getProfileId();
        if (profileId != null) {
            entitlementsService.requireFeature(profileId, FEATURE);
        }

        YearMonth target = month != null ? month : monthFromWorkspaceName(workspace.getName());
        if (target == null) {
            throw new AppException(ErrorCode.EXPORT_MONTH_UNRESOLVED);
        }

        List<Task> all = taskRepository.findByWorkspaceId(workspaceId).stream()
                .sorted(Comparator.comparing(Task::getDeadline, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Task::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (all.size() > MAX_ROWS) {
            throw new AppException(ErrorCode.EXPORT_TOO_LARGE);
        }
        List<Task> byDeadline = all.stream().filter(t -> inMonth(t.getDeadline(), target)).toList();
        List<Task> byCreatedAt = all.stream().filter(t -> inMonth(t.getCreatedAt(), target)).toList();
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

        Lookups lookups = load(selected);
        List<Row> rows = selected.stream().map(t -> toRow(t, lookups)).toList();
        User exporter = userRepository.findById(userId).orElse(null);
        Export export = new Export(workspace.getName(), workspaceId, profileId, target, filterBasis,
                vn(LocalDateTime.now(clock)),
                exporter == null ? userId : firstNonBlank(exporter.getUsername(), exporter.getEmail(), userId),
                byDeadline.size(), byCreatedAt.size(), rows, whiteLabelName(profileId));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            MonthlyTaskWorkbookWriter.write(export, out);
        } catch (IOException e) {
            throw new UncheckedIOException("BG5: không dựng được workbook cho workspace " + workspaceId, e);
        }
        auditLogService.record(workspaceId, profileId, userId, AUDIT_ACTION, "Workspace", workspaceId);
        log.info("BG5 export: workspace={} month={} basis={} rows={} by={}", workspaceId, target, filterBasis, rows.size(), userId);
        return new ExportFile(fileName(workspace.getName(), target), out.toByteArray());
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    static YearMonth monthFromWorkspaceName(String name) {
        if (name == null) {
            return null;
        }
        Matcher m = MONTH_IN_NAME.matcher(name);
        if (!m.find()) {
            return null;
        }
        int month = Integer.parseInt(m.group(1));
        int year = Integer.parseInt(m.group(2));
        return month >= 1 && month <= 12 ? YearMonth.of(year, month) : null;
    }

    /** {@code utc} là LocalDateTime lưu UTC; so tháng theo múi VN — đúng {@code matchesVietnamMonth} của hệ cũ. */
    static boolean inMonth(LocalDateTime utc, YearMonth target) {
        if (utc == null) {
            return false;
        }
        ZonedDateTime vn = utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(VN);
        return YearMonth.from(vn).equals(target);
    }

    static String vn(LocalDateTime utc) {
        return utc == null ? "" : utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(VN).format(VN_FORMAT);
    }

    /** D-BG-12: {@code {workspace}_{YYYY-MM}_backup.xlsx}, ký tự cấm → "-", khoảng trắng → "_" (đúng {@code sanitizeFilename}). */
    static String fileName(String workspaceName, YearMonth month) {
        String safe = FILENAME_FORBIDDEN.matcher(workspaceName == null ? "workspace" : workspaceName).replaceAll("-")
                .replaceAll("\\s+", "_").trim();
        if (safe.isBlank()) {
            safe = "workspace";
        }
        return safe + "_" + month + "_backup.xlsx";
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

    private static Row toRow(Task t, Lookups l) {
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
                t.getStatus(), t.getType(), vn(t.getDeadline()), Boolean.TRUE.equals(t.getIsArchived()),
                t.getWageVND(), t.getJobPriceUSD(), t.getValue(), vn(t.getCreatedAt()), vn(t.getUpdatedAt()));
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
