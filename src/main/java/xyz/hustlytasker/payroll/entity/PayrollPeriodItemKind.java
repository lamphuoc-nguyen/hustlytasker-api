package xyz.hustlytasker.payroll.entity;

/** {@code "PayrollPeriodItem".kind} (V82 CHECK), stored as text. */
public enum PayrollPeriodItemKind {
    /** One completed task as it stood when its period was locked. At most one per task, ever (partial unique on taskId). */
    TASK,
    /** An amount an admin added to an OPEN period with a reason, optionally against the item of an earlier period. */
    ADJUSTMENT
}
