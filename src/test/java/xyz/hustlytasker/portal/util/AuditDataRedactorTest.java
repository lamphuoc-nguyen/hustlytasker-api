package xyz.hustlytasker.portal.util;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P7 C4/C6 — {@code redactSensitive} (sequence msg#17).
 *
 * <p>Không dùng Spring: lớp này chỉ cần một {@code ObjectMapper}, và một unit test thuần chạy trong mili
 * giây thay vì 20 giây boot Testcontainers. Điều duy nhất nó KHÔNG chứng minh là bean được nối đúng — việc
 * đó do Giai đoạn E ở tầng endpoint.
 */
class AuditDataRedactorTest {

    private final AuditDataRedactor redactor = new AuditDataRedactor(new ObjectMapper());

    @Test
    void nullAndBlankGiveBackNull() {
        assertNull(redactor.redact(null));
        assertNull(redactor.redact(""));
        assertNull(redactor.redact("   "));
    }

    @Test
    void theThreeKeywordsFromTheDiagramAreRedacted() {
        String out = redactor.redact("""
                {"password":"hunter2","token":"abc","secret":"s3cr3t","note":"giữ nguyên"}
                """);

        assertTrue(out.contains(AuditDataRedactor.REDACTED));
        assertFalse(out.contains("hunter2"), "mật khẩu không được lọt ra");
        assertFalse(out.contains("abc"));
        assertFalse(out.contains("s3cr3t"));
        assertTrue(out.contains("giữ nguyên"), "trường không nhạy cảm phải giữ nguyên — che tất cả thì "
                + "trang audit mất luôn giá trị điều tra");
    }

    /** Khớp {@code contains}, không phân biệt hoa thường — {@code passwordHash}, {@code refreshToken}, ... */
    @Test
    void matchingIsSubstringAndCaseInsensitive() {
        String out = redactor.redact("""
                {"passwordHash":"x","refreshToken":"y","CLIENT_SECRET":"z","apiTokenId":"w"}
                """);

        assertFalse(out.contains("\"x\""));
        assertFalse(out.contains("\"y\""));
        assertFalse(out.contains("\"z\""));
        assertFalse(out.contains("\"w\""));
    }

    /** Một payload lồng phải bị che y như payload phẳng — bug hay gặp nhất của loại util này. */
    @Test
    void nestedObjectsAndArraysAreRedactedAtEveryDepth() {
        String out = redactor.redact("""
                {"user":{"name":"an","password":"p1"},
                 "sessions":[{"token":"t1"},{"token":"t2"}],
                 "deep":{"a":{"b":{"secret":"s1"}}}}
                """);

        assertFalse(out.contains("p1"), "lồng 1 cấp");
        assertFalse(out.contains("t1"), "trong mảng");
        assertFalse(out.contains("t2"));
        assertFalse(out.contains("s1"), "lồng 3 cấp");
        assertTrue(out.contains("an"), "trường thường ở cùng object vẫn giữ");
    }

    /** Khoá nhạy cảm mang cả một cây con ⇒ che cả cây, không đi xuống che từng lá. */
    @Test
    void aSensitiveKeyHidesItsWholeSubtree() {
        String out = redactor.redact("""
                {"credentials":{"user":"an","pass":"p"},"secretBundle":{"k":"v"}}
                """);

        assertTrue(out.contains("an"), "'credentials' KHÔNG khớp ba từ khoá — không tự thêm từ mới");
        assertFalse(out.contains("\"v\""), "'secretBundle' khớp 'secret' ⇒ cả object bên dưới biến mất");
    }

    /**
     * Không parse được ⇒ {@code null}, KHÔNG trả nguyên bản.
     *
     * <p>Đây là assertion mang tính bảo mật chứ không phải xử lý lỗi: một khối JSON hỏng vẫn có thể chứa
     * mật khẩu ở dạng đọc được, nên "không hiểu được thì trả nguyên si" là đúng cách làm rò dữ liệu.
     */
    @Test
    void unparseableInputFailsClosedInsteadOfPassingThrough() {
        String malformed = "{\"password\":\"hunter2\", ";

        String out = redactor.redact(malformed);

        assertNull(out, "không đọc được thì không khẳng định được là an toàn");
    }

    /** JSON hợp lệ nhưng không phải object — mảng, số, chuỗi — không được làm vỡ. */
    @Test
    void nonObjectJsonRootsSurviveWithoutCrashing() {
        assertEquals("[1,2,3]", redactor.redact("[1,2,3]"));
        assertEquals("42", redactor.redact("42"));
        assertNull(redactor.redact("null"), "JSON null ⇒ không có gì để trả");
        assertTrue(redactor.redact("[{\"token\":\"t\"}]").contains(AuditDataRedactor.REDACTED),
                "mảng object ở gốc vẫn phải được che");
    }
}
