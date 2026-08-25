package xyz.hustlytasker.task.util;

import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;

public class TaskFieldMasker {

    /**
     * Masks sensitive client price/profit fields (non-admin) and Frame.io login credentials
     * (non-admin, non-owner). {@code isOwner} = caller is the task's CURRENT assignee — an
     * unclaimed task or one assigned to someone else must not leak its credentials either.
     */
    public static TaskResponse mask(TaskResponse res, boolean isAdmin, boolean isOwner) {
        if (res == null) {
            return null;
        }
        if (!isAdmin) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
        }
        if (!isAdmin && !isOwner) {
            res.setFramePassword(null);
            res.setFrameUsername(null);
        }
        return res;
    }

    /**
     * Overload for TaskListItemResponse list items.
     */
    public static TaskListItemResponse mask(TaskListItemResponse res, boolean isAdmin) {
        if (res == null) {
            return null;
        }
        if (!isAdmin) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
        }
        return res;
    }
}