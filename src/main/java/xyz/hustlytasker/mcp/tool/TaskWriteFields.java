package xyz.hustlytasker.mcp.tool;

import xyz.hustlytasker.mcp.server.McpArgs;

/** Schema dùng chung cho các trường task mà create_task / update_task / bulk_update nhận — cùng tên với DTO request của app. */
final class TaskWriteFields {

    private TaskWriteFields() {
    }

    /** Trường mà cả ba tool đều có. */
    static Object[] common() {
        return new Object[]{
                "deadline", McpArgs.dateTime("Deadline."),
                "type", McpArgs.str("Task type label, e.g. 'Short form'.", 1, 100),
                "value", McpArgs.number("Task value as in the app's Value field."),
                "jobPriceUSD", McpArgs.number("Price charged to the client, in USD (admins only see and set money)."),
                "wageVND", McpArgs.number("Wage paid to the assignee, in VND."),
                "exchangeRate", McpArgs.number("USD to VND rate used for profit."),
                "notesVi", McpArgs.str("Notes in Vietnamese.", 0, 50_000),
                "notesEn", McpArgs.str("Notes in English.", 0, 50_000),
                "fileLink", McpArgs.str("Link to the files.", 0, 2_000),
                "collectFilesLink", McpArgs.str("Link where the assignee collects files.", 0, 2_000)
        };
    }

    /** {@link #common} + title, references, resources (create_task / update_task). */
    static Object[] single() {
        return McpArgs.concat(common(),
                "title", McpArgs.str("Task title.", 1, 500),
                "references", McpArgs.str("References.", 0, 50_000),
                "resources", McpArgs.str("Resources.", 0, 50_000));
    }
}
