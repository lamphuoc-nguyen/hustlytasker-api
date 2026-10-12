package xyz.hustlytasker.task.dto.request;

import lombok.*;
import xyz.hustlytasker.task.util.TaskResourceFormat;

// AF F4 (AF-17, D-AF-23) — subfield link của hai chuỗi đóng gói Task.resources (RAW/BROLL/SUBMISSION) và Task.references (REF/SCRIPT).
// null = giữ subfield của chính từng task; chuỗi (kể cả rỗng) = đặt lại subfield đó cho cả lô. Xem TaskResourceFormat.
// QA VQ-16: also the `links` of CreateTaskRequest and of each CreateTaskBatchRequest.Row — create writes them inside its own
// transaction through the SAME merge as the bulk route (mergeInto*), so the packing has one owner and a task is never
// created without the links it was sent with.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskLinks {

    private String linkRaw;

    private String linkBroll;

    private String submissionFolder;

    private String referenceLink;

    private String scriptLink;

    public boolean touchesResources() {
        return linkRaw != null || linkBroll != null || submissionFolder != null;
    }

    public boolean touchesReferences() {
        return referenceLink != null || scriptLink != null;
    }

    /** {@code current} (a task's packed {@code resources}, may be null) with the subfields this object sets merged in. */
    public String mergeIntoResources(String current) {
        return TaskResourceFormat.mergeResources(current, linkRaw, linkBroll, submissionFolder);
    }

    /** {@code current} (a task's packed {@code references}, may be null) with the subfields this object sets merged in. */
    public String mergeIntoReferences(String current) {
        return TaskResourceFormat.mergeReferences(current, referenceLink, scriptLink);
    }
}
