package xyz.hustlytasker.mcp.tool;

import xyz.hustlytasker.mcp.server.McpArgs;

/** Schema dùng chung cho các trường task mà create_task / update_task / bulk_update nhận — cùng tên với DTO request của app. */
final class TaskWriteFields {

    private TaskWriteFields() {
    }

    /**
     * Trường mà cả ba tool đều có. {@code fileLink} (thư mục Delivery — nơi editor giao thành phẩm) chỉ có ở update_task và
     * bulk_update ({@link #delivery}): lúc tạo task Delivery luôn rỗng (QA VQ-16, catalogue [ADD-02] b), nên create_task không
     * nhận nó — một agent đính "link file nguồn" vào đó là để nhầm vào thư mục giao hàng.
     */
    static Object[] common() {
        return new Object[]{
                "deadline", McpArgs.dateTime("Deadline."),
                "type", McpArgs.str("Task type label, e.g. 'Short form'.", 1, 100),
                "value", McpArgs.number("Editor's pay in VND (what payroll counts). Same figure as wageVND: send one, or both equal."),
                "jobPriceUSD", McpArgs.number("Price charged to the client, in USD (admins only see and set money)."),
                "wageVND", McpArgs.number("Editor's pay in VND. Same figure as value: send one, or both equal."),
                "exchangeRate", McpArgs.number("USD to VND rate used for profit."),
                "notesVi", McpArgs.str("Notes in Vietnamese (legacy). Rich text as HTML (b, i, u, s, h2, ul/ol/li, a href, div, br); plain text is accepted and its line breaks are kept.", 0, 50_000),
                "notesEn", McpArgs.str("Task notes shown in the app. Rich text as HTML (b, i, u, s, h2, ul/ol/li, a href, div, br); plain text is accepted and its line breaks are kept.", 0, 50_000),
                "collectFilesLink", McpArgs.str("Link where the assignee collects files.", 0, 2_000),
                // Payroll period round A (§4.4): which pay period the task counts in — an OPEN one (list_payroll_periods).
                "payrollPeriodId", McpArgs.id("Payroll period id (an OPEN one from list_payroll_periods). Omit to keep it; a "
                        + "new task without it goes to the newest open period.")
        };
    }

    /** {@code fields} + the Delivery folder — for update_task and bulk_update only (see {@link #common}). */
    static Object[] delivery(Object[] fields) {
        return McpArgs.concat(fields,
                "fileLink", McpArgs.str("Delivery folder: where the finished work is delivered (not the source files).", 0, 2_000));
    }

    /** {@link #common} + title, references, resources (create_task / update_task). */
    static Object[] single() {
        return McpArgs.concat(common(),
                "title", McpArgs.str("Task title.", 1, 500),
                "references", McpArgs.str("References.", 0, 50_000),
                "resources", McpArgs.str("Resources.", 0, 50_000));
    }
}
