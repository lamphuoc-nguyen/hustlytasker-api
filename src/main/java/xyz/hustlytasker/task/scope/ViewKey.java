package xyz.hustlytasker.task.scope;

/** The three D6 views (SPEC.md §2.1.1): each has its own per-person key in {@code tenant::access}. */
public enum ViewKey {
    WORKLOAD,
    CALENDAR,
    ANALYTICS
}
