package xyz.hustlytasker.review.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * BG3 (Q-BG-1 = (a)) — ánh xạ {@code Plan.videoQuality} → hai nút chi phí Mux. Đây là cần gạt tiền: một giá trị lạ mở nhầm
 * 4K là trả tiền cho mọi gói, nên mặc định phải là mức rẻ nhất, không phải mức cao nhất.
 */
class MuxEncodeProfileTest {

    @Test
    void scaleOpensTheFourKTierButStillEncodesBasic() {
        MuxEncodeProfile p = MuxEncodeProfile.forPlanQuality("UHD_4K");
        assertEquals("2160p", p.maxResolutionTier(), "Scale bán \"4K tới độ phân giải gốc\"");
        assertEquals("basic", p.videoQuality(), "Q-BG-1 = (a): encode miễn phí ở mọi gói");
    }

    @ParameterizedTest
    @ValueSource(strings = {"HD_1080P", "BASIC"})
    void studioAndAgencyStayAtTenEightyBasic(String planQuality) {
        assertEquals(MuxEncodeProfile.DEFAULT, MuxEncodeProfile.forPlanQuality(planQuality));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "uhd_4k", "4K", "PREMIUM"})
    void unknownOrMissingPlanQualityFallsBackToTodaysBehaviour(String planQuality) {
        // BG-2: workspace không gói / seed sai ⇒ đúng thứ Java gửi trước BG3 (basic, 1080p mặc định của Mux).
        assertEquals(new MuxEncodeProfile("basic", "1080p"), MuxEncodeProfile.forPlanQuality(planQuality));
    }
}
