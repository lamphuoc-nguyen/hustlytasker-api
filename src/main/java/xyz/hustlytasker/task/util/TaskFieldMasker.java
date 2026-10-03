package xyz.hustlytasker.task.util;

import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;

public class TaskFieldMasker {

    /**
     * Masks sensitive client price/profit fields (non-admin) and Frame.io login credentials AND
     * {@code wageVND} (non-admin, non-owner). {@code isOwner} = caller is the task's CURRENT assignee —
     * an unclaimed task or one assigned to someone else must not leak its credentials or pay either.
     *
     * <p><b>OPEN_ITEMS H3, closed 2026-08-30 (F13 Giai đoạn E):</b> {@code wageVND} used to pass through
     * unmasked for every workspace MEMBER, same shape the framePassword/frameUsername leak had before the
     * F05 2026-08-19 patch — any editor could read any OTHER editor's per-task pay on every endpoint that
     * routes through this method. Joined into the same {@code !isAdmin && !isOwner} branch as the
     * credential fields rather than a new one: the assignee of a task obviously still needs to see their
     * own wage, exactly the same "self" exception credentials already had.
     */
    public static TaskResponse mask(TaskResponse res, boolean isAdmin, boolean isOwner) {
        if (res == null) {
            return null;
        }
        if (!isAdmin) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
            res.setClientPrice(null);
            // The VND per dollar the client's price was converted at — the agency's figure, like the price itself.
            res.setExchangeRate(null);
        }
        if (!isAdmin && !isOwner) {
            res.setFramePassword(null);
            res.setFrameUsername(null);
            res.setWageVND(null);
            res.setEditorAmount(null);
            // `value` is the editor's pay too (payroll counts it; wageVND falls back to it) — it leaked another
            // editor's pay through GET /tasks/{id} while wageVND was hidden.
            res.setValue(null);
        }
        return res;
    }

    /**
     * Overload for TaskListItemResponse list items, when the caller isn't known: a non-admin sees no money at all.
     */
    public static TaskListItemResponse mask(TaskListItemResponse res, boolean isAdmin) {
        return mask(res, isAdmin, null);
    }

    /**
     * List items, same rule as the detail: client price and profit are admin-only; the editor's pay is shown to an
     * admin and to the task's own assignee (their pay), never to another member.
     */
    public static TaskListItemResponse mask(TaskListItemResponse res, boolean isAdmin, String callerUserId) {
        if (res == null) {
            return null;
        }
        if (!isAdmin) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
            res.setClientPrice(null);
            res.setExchangeRate(null);
            boolean isOwner = callerUserId != null && callerUserId.equals(res.getAssigneeId());
            if (!isOwner) {
                res.setWageVND(null);
            res.setEditorAmount(null);
            }
        }
        return res;
    }
}