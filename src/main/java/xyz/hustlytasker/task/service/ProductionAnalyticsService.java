package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.response.ProductionAnalyticsResponse;

import java.time.LocalDate;

/** Velox "Production analytics" (VX-D25): the workspace's pipeline in numbers. Workspace managers (ADMIN+). */
public interface ProductionAnalyticsService {

    /**
     * @param from      inclusive, or null for no lower bound
     * @param to        inclusive, or null for no upper bound
     * @param assigneeId only this member's tasks, or null
     * @param clientId  only this project — a brand includes its campaigns — or null
     * @param periodId  round B (plan §4.6): only this payroll period's tasks; null/blank = the default period
     *                  ({@code PayrollPeriodQuery.reportScope}: newest OPEN, else newest LOCKED/CLOSED, else the whole
     *                  workspace); {@code "all"} = the whole workspace; another workspace's / unknown ⇒ 404 / 1603
     */
    ProductionAnalyticsResponse get(String callerUserId, String workspaceId, LocalDate from, LocalDate to,
                                    String assigneeId, Integer clientId, String periodId);
}
