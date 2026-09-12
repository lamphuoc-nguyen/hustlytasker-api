package xyz.hustlytasker.review.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** RV H3 — Content-Disposition của URL tải: tên tiếng Việt nguyên vẹn qua filename*, không bẻ được header. */
class ContentDispositionsTest {

    @Test
    void vietnameseSurvivesInFilenameStarWithAnAsciiFallback() {
        assertEquals("attachment; filename=\"Ban cuoi.mp4\"; filename*=UTF-8''B%E1%BA%A3n%20cu%E1%BB%91i.mp4",
                ContentDispositions.attachment("Bản cuối.mp4"));
    }

    @Test
    void quotesAndLineBreaksCannotBreakTheHeader() {
        assertEquals("attachment; filename=\"Doan _cat___1.mp4\"; "
                        + "filename*=UTF-8''%C4%90o%E1%BA%A1n%20%22c%E1%BA%AFt%22%0D%0A1.mp4",
                ContentDispositions.attachment("Đoạn \"cắt\"\r\n1.mp4"));
    }

    @Test
    void aBlankNameFallsBackToDownload() {
        assertEquals("attachment; filename=\"download\"; filename*=UTF-8''download", ContentDispositions.attachment("  "));
    }
}
