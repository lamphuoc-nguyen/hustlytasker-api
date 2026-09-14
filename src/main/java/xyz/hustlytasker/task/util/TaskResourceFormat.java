package xyz.hustlytasker.task.util;

/**
 * AF F4 (AF-17, D-AF-23) — định dạng đóng gói của hai cột {@code Task.resources} và {@code Task.references}, đúng như dữ liệu đang nằm
 * trong DB (hệ cũ {@code agency_manager/src/lib/task-resource-format.ts} ghi ra):
 * <ul>
 *   <li>{@code resources} = {@code "RAW: <link> | BROLL: <link> | SUBMISSION: <link>"}; chuỗi không mở đầu bằng {@code RAW:} là định
 *       dạng cũ hơn nữa — cả chuỗi là link RAW.</li>
 *   <li>{@code references} = {@code "REF:<link> | SCRIPT:<link>"} khi có script, còn không thì chỉ link REF trơn; chuỗi không mở đầu
 *       bằng {@code REF:} là link REF.</li>
 * </ul>
 *
 * <p>Đây là hợp đồng DỮ LIỆU của hàng đang có, không phải chi tiết cài đặt để thiết kế lại: đổi khoảng trắng hay dấu phân cách là FE đọc
 * hỏng hàng cũ. Lý do server phải hiểu nó: sửa link HÀNG LOẠT chỉ đổi đúng subfield người dùng sửa, mỗi task giữ các link còn lại của
 * riêng nó — ghi nguyên chuỗi của một task lên cả lô là ghi đè RAW/BROLL/SCRIPT của mọi task khác.
 */
public final class TaskResourceFormat {

    private static final String RAW = "RAW:";
    private static final String BROLL = "BROLL:";
    private static final String SUBMISSION = "SUBMISSION:";
    private static final String REF = "REF:";
    private static final String SCRIPT = "SCRIPT:";

    private TaskResourceFormat() {
    }

    public record ResourceLinks(String linkRaw, String linkBroll, String submissionFolder) {
    }

    public record ReferenceLinks(String referenceLink, String scriptLink) {
    }

    public static ResourceLinks parseResources(String packed) {
        if (packed == null || packed.isEmpty()) {
            return new ResourceLinks("", "", "");
        }
        if (!packed.startsWith(RAW)) {
            return new ResourceLinks(packed, "", "");
        }
        String raw = "";
        String broll = "";
        String submission = "";
        for (String part : packed.split("\\|", -1)) {
            String segment = part.trim();
            if (segment.startsWith(RAW)) {
                raw = segment.substring(RAW.length()).trim();
            } else if (segment.startsWith(BROLL)) {
                broll = segment.substring(BROLL.length()).trim();
            } else if (segment.startsWith(SUBMISSION)) {
                submission = segment.substring(SUBMISSION.length()).trim();
            }
        }
        return new ResourceLinks(raw, broll, submission);
    }

    /** Cả ba trống ⇒ chuỗi rỗng. */
    public static String packResources(ResourceLinks links) {
        String raw = trim(links.linkRaw());
        String broll = trim(links.linkBroll());
        String submission = trim(links.submissionFolder());
        if (raw.isEmpty() && broll.isEmpty() && submission.isEmpty()) {
            return "";
        }
        return "RAW: " + raw + " | BROLL: " + broll + " | SUBMISSION: " + submission;
    }

    public static ReferenceLinks parseReferences(String packed) {
        if (packed == null || packed.isEmpty()) {
            return new ReferenceLinks("", "");
        }
        if (!packed.startsWith(REF)) {
            return new ReferenceLinks(packed, "");
        }
        String ref = "";
        String script = "";
        for (String part : packed.split("\\|", -1)) {
            String segment = part.trim();
            if (segment.startsWith(REF)) {
                ref = segment.substring(REF.length()).trim();
            } else if (segment.startsWith(SCRIPT)) {
                script = segment.substring(SCRIPT.length()).trim();
            }
        }
        return new ReferenceLinks(ref, script);
    }

    /** Không có script ⇒ chỉ link REF trơn (đúng cách màn sửa một task ghi); cả hai trống ⇒ chuỗi rỗng. */
    public static String packReferences(ReferenceLinks links) {
        String ref = trim(links.referenceLink());
        String script = trim(links.scriptLink());
        if (ref.isEmpty() && script.isEmpty()) {
            return "";
        }
        if (!script.isEmpty()) {
            return REF + ref + " | " + SCRIPT + script;
        }
        return ref;
    }

    /** {@code null} = giữ subfield của chính task này; chuỗi (kể cả rỗng) = đặt lại subfield đó. */
    public static String mergeResources(String current, String linkRaw, String linkBroll, String submissionFolder) {
        ResourceLinks existing = parseResources(current);
        return packResources(new ResourceLinks(
                linkRaw != null ? linkRaw : existing.linkRaw(),
                linkBroll != null ? linkBroll : existing.linkBroll(),
                submissionFolder != null ? submissionFolder : existing.submissionFolder()));
    }

    /** Cùng quy ước {@link #mergeResources}. */
    public static String mergeReferences(String current, String referenceLink, String scriptLink) {
        ReferenceLinks existing = parseReferences(current);
        return packReferences(new ReferenceLinks(
                referenceLink != null ? referenceLink : existing.referenceLink(),
                scriptLink != null ? scriptLink : existing.scriptLink()));
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
