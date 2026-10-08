package xyz.hustlytasker.task.entity;

/**
 * VX-TASK-COLUMN-MENU-001 — the six kinds of custom column the "Add column" menu offers. Fixed at creation: changing a
 * column's type would silently reinterpret every value already stored under it.
 */
public enum TaskColumnType {
    TEXT,
    NUMBER,
    DATE,
    /** "Link / Raw files" — a full http(s) address, which is also what the project's own storage folders are. */
    LINK,
    /** One of the column's own options. */
    SELECT,
    CHECKBOX
}
