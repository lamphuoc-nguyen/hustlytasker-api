package xyz.hustlytasker.hq.entity;

/** What a line of an HQ item's history records. Stored by name (text), so adding one needs no migration. */
public enum HqActivityKind {
    CREATED,
    RENAMED,
    MOVED,
    ASSIGNED,
    DUE_DATE,
    FIELDS,
    DOCUMENT_EDITED,
    ANNOUNCED,
    FILE_ADDED,
    FILE_REMOVED
}
