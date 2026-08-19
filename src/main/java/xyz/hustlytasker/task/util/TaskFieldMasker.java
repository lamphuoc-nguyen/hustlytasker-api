package xyz.hustlytasker.task.util;

import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;

public class TaskFieldMasker {

    /**
     * Masks sensitive client price and profit fields for non-admin users.
     */
    public static TaskResponse mask(TaskResponse res, boolean isAdmin) {
        if (res == null) {
            return null;
        }
        if (!isAdmin) {
            res.setJobPriceUSD(null);
            res.setProfitVND(null);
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