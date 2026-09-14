package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.util.TaskResourceFormat.ReferenceLinks;
import xyz.hustlytasker.task.util.TaskResourceFormat.ResourceLinks;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * AF F4 (AF-17) — ghim đúng các ca của {@code agency_manager/src/lib/task-resource-format.ts}: định dạng là hợp đồng dữ liệu của hàng
 * đang có trong DB, lệch một khoảng trắng là FE đọc hỏng hàng cũ.
 */
class TaskResourceFormatTest {

    @Test
    void parseResourcesReadsThePackedFormatAndTreatsAnythingElseAsTheRawLink() {
        assertEquals(new ResourceLinks("", "", ""), TaskResourceFormat.parseResources(null));
        assertEquals(new ResourceLinks("", "", ""), TaskResourceFormat.parseResources(""));
        assertEquals(new ResourceLinks("a", "b", "s"), TaskResourceFormat.parseResources("RAW: a | BROLL: b | SUBMISSION: s"));
        assertEquals(new ResourceLinks("a", "", ""), TaskResourceFormat.parseResources("RAW: a | BROLL:  | SUBMISSION: "));
        assertEquals(new ResourceLinks(" https://old.example ", "", ""), TaskResourceFormat.parseResources(" https://old.example "));
    }

    @Test
    void packResourcesWritesAllThreeSegmentsOrNothing() {
        assertEquals("", TaskResourceFormat.packResources(new ResourceLinks(" ", null, "")));
        assertEquals("RAW: a | BROLL:  | SUBMISSION: ", TaskResourceFormat.packResources(new ResourceLinks(" a ", "", null)));
        assertEquals("RAW: a | BROLL: b | SUBMISSION: s", TaskResourceFormat.packResources(new ResourceLinks("a", "b", "s")));
    }

    @Test
    void referencesArePlainUnlessThereIsAScript() {
        assertEquals(new ReferenceLinks("https://ref.example", ""), TaskResourceFormat.parseReferences("https://ref.example"));
        assertEquals(new ReferenceLinks("r", "s"), TaskResourceFormat.parseReferences("REF:r | SCRIPT:s"));
        assertEquals(new ReferenceLinks("", ""), TaskResourceFormat.parseReferences(null));
        assertEquals("r", TaskResourceFormat.packReferences(new ReferenceLinks(" r ", "")));
        assertEquals("REF: | SCRIPT:s", TaskResourceFormat.packReferences(new ReferenceLinks("", "s")));
        assertEquals("", TaskResourceFormat.packReferences(new ReferenceLinks("", " ")));
    }

    @Test
    void mergeChangesOnlyTheSubfieldsThatWereSentAndAnEmptyStringClearsOne() {
        String packed = "RAW: a1 | BROLL: b1 | SUBMISSION: s1";
        assertEquals("RAW: a1 | BROLL: x | SUBMISSION: s1", TaskResourceFormat.mergeResources(packed, null, "x", null));
        assertEquals("RAW: a1 | BROLL:  | SUBMISSION: s1", TaskResourceFormat.mergeResources(packed, null, "", null));
        assertEquals("", TaskResourceFormat.mergeResources("RAW: a1 | BROLL:  | SUBMISSION: ", "", null, null));
        assertEquals("RAW: https://old.example | BROLL: x | SUBMISSION: ",
                TaskResourceFormat.mergeResources("https://old.example", null, "x", null));

        assertEquals("REF:r1 | SCRIPT:y", TaskResourceFormat.mergeReferences("REF:r1 | SCRIPT:sc1", null, "y"));
        assertEquals("r1", TaskResourceFormat.mergeReferences("REF:r1 | SCRIPT:sc1", null, ""));
        assertEquals("REF:https://ref.example | SCRIPT:y", TaskResourceFormat.mergeReferences("https://ref.example", null, "y"));
    }
}
