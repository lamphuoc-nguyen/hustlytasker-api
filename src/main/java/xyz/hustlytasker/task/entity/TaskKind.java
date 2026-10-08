package xyz.hustlytasker.task.entity;

/**
 * What a task delivers — picked from "New task" (VX-D26) and fixed after that. Stored as text (V38, CHECK).
 */
public enum TaskKind {
    /** Video, image or audio — uploaded, versioned and reviewed. */
    MEDIA,
    /** Script, brief or other text written in the app's editor ({@code Task.document}). */
    DOCUMENT,
    /** One main deliverable grouping several outputs (variants/formats), each with its own version history. */
    PARENT
}
