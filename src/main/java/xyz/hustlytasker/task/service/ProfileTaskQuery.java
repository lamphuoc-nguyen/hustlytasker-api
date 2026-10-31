package xyz.hustlytasker.task.service;

/**
 * What Global View asks of an agency's list. {@code status}, {@code assigneeId}, {@code clientId} and {@code filter} mean what they
 * mean on a folder's list. {@code finished}: true = completed tasks, false = the open ones, null = both. {@code text}: the title
 * contains it, ignoring case; null or blank = any.
 */
public record ProfileTaskQuery(String status, String assigneeId, Integer clientId, TaskListFilter filter, Boolean finished, String text) {

    public ProfileTaskQuery {
        filter = filter == null ? TaskListFilter.NONE : filter;
        text = text == null ? "" : text.trim();
    }
}
