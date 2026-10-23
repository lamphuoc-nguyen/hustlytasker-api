package xyz.hustlytasker.task.util;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.scope.MoneyVisibility;

import java.util.Set;

public class TaskFieldMasker {

    /**
     * Masks a task's money by the caller's {@link MoneyVisibility} (video review R2, SPEC.md §2.1.3 / §3.2 — D6 money is its
     * own permission, VIEW_MONEY) and its Frame.io login by the role rule that predates it.
     *
     * <ul>
     *   <li>Client money — {@code jobPriceUSD}, {@code profitVND}, {@code clientPrice}, {@code exchangeRate}: only when
     *       VIEW_MONEY covers the task's project. Before R2 this was "workspace OWNER/ADMIN"; a Supervisor without Money now
     *       sees none of it (owner answer Q2 = A).</li>
     *   <li>Editor pay — {@code wageVND}, {@code editorAmount}, {@code value}: the same, or the caller is the task's CURRENT
     *       assignee (their own pay, exactly as before; OPEN_ITEMS H3).</li>
     *   <li>Frame.io credentials — not money and unchanged: a workspace admin ({@code isAdmin}) or the current assignee.</li>
     * </ul>
     *
     * <p>A null {@code money} hides every figure (fail closed).
     */
    public static TaskResponse mask(TaskResponse res, MoneyVisibility money, boolean isAdmin) {
        if (res == null) {
            return null;
        }
        String viewer = money == null ? null : money.viewerUserId();
        boolean isAssignee = viewer != null && viewer.equals(res.getAssigneeId());
        if (money == null || !money.clientMoney(res.getClientId())) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
            res.setClientPrice(null);
            // The VND per dollar the client's price was converted at — the agency's figure, like the price itself.
            res.setExchangeRate(null);
        }
        if (money == null || !money.wage(res.getClientId(), res.getAssigneeId())) {
            res.setWageVND(null);
            res.setEditorAmount(null);
            // `value` is the editor's pay too (payroll counts it; wageVND falls back to it).
            res.setValue(null);
        }
        if (!isAdmin && !isAssignee) {
            res.setFramePassword(null);
            res.setFrameUsername(null);
        }
        return res;
    }

    /**
     * BE-SAL (D2): the {@code Task} fields that are money — editor pay ({@code value}, {@code wageVND}, {@code editorAmount})
     * and client money ({@code jobPriceUSD}, {@code profitVND}, {@code clientPrice}, {@code exchangeRate}).
     */
    public static final Set<String> MONEY_SORT_PROPERTIES = Set.of(
            "value", "wageVND", "editorAmount", "jobPriceUSD", "profitVND", "clientPrice", "exchangeRate");

    /**
     * BE-SAL (D2): a task list may not be ordered by money. The figures are masked per row, but the ORDER of a page sorted by
     * pay would still rank other people's wages for a reader without VIEW_MONEY (a ranking oracle). Refused for every
     * caller — as the Global list ({@code ProfileTaskService}) and the MCP tools already do — so the answer itself says
     * nothing about the caller's access. Sorting by pay is a screen-side matter for readers who see the figures.
     */
    public static Pageable requireNoMoneySort(Pageable pageable) {
        if (pageable == null) {
            return null;
        }
        for (Sort.Order order : pageable.getSort()) {
            String property = order.getProperty();
            String leaf = property.substring(property.lastIndexOf('.') + 1);
            if (MONEY_SORT_PROPERTIES.stream().anyMatch(money -> money.equalsIgnoreCase(leaf))) {
                throw new AppException(ErrorCode.BAD_REQUEST, "Task lists cannot be sorted by pay or price");
            }
        }
        return pageable;
    }

    /** List items, same money rule as the detail (list items carry no Frame.io login). */
    public static TaskListItemResponse mask(TaskListItemResponse res, MoneyVisibility money) {
        if (res == null) {
            return null;
        }
        if (money == null || !money.clientMoney(res.getClientId())) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
            res.setClientPrice(null);
            res.setExchangeRate(null);
        }
        if (money == null || !money.wage(res.getClientId(), res.getAssigneeId())) {
            res.setWageVND(null);
            res.setEditorAmount(null);
        }
        return res;
    }
}
