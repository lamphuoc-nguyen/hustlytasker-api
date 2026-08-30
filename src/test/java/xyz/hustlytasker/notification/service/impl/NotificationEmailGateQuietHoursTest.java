// Cùng package với NotificationEmailGateImpl vì isInQuietHours là package-private — gọi thẳng được từ
// đây mà không phải nới visibility của production code, cùng thủ thuật WorkspaceInvitationNotifyTest
// đã dùng cho InvitationLazyExpiryWriter.
package xyz.hustlytasker.notification.service.impl;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.hustlytasker.notification.QuietHoursCases;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * F12 Giai đoạn D — bản {@code isInQuietHours} của CỔNG EMAIL, chạy bảng
 * {@link QuietHoursCases}. Bản song sinh ở
 * {@code xyz.hustlytasker.notification.scheduler.NotificationDigestQuietHoursTest} chạy ĐÚNG bảng này
 * qua bản cài của cron digest — xem javadoc {@link QuietHoursCases} về vì sao hai bản tồn tại và vì sao
 * việc chúng trôi lệch nhau là một lỗi thật chứ không phải chuyện thẩm mỹ.
 *
 * <p>Unit test thuần, không Spring context: thứ đang kiểm là số học của một khoảng giờ, và dựng cả một
 * ứng dụng để kiểm nó sẽ đổi một khẳng định tất định lấy một khẳng định phụ thuộc đồng hồ hệ thống.
 * {@code Clock} cố định (F05 A9) là thứ làm cho nó tất định; mọi dependency khác truyền {@code null} vì
 * nhánh code này không chạm tới cái nào.
 */
class NotificationEmailGateQuietHoursTest {

    @TestFactory
    List<DynamicTest> quietHoursWindowMatchesTheSharedTable() {
        return QuietHoursCases.all().stream()
                .map(c -> DynamicTest.dynamicTest(
                        "gate: " + c.start() + "→" + c.end() + " lúc " + c.hourOfDay() + "h ⇒ "
                                + c.expected() + " (" + c.why() + ")",
                        () -> {
                            NotificationEmailGateImpl gate = new NotificationEmailGateImpl(
                                    null, null, null, null, null,
                                    QuietHoursCases.clockAtLocalHour(c.hourOfDay()));
                            ReflectionTestUtils.setField(gate, "quietHoursZone", QuietHoursCases.ZONE);

                            assertEquals(c.expected(), gate.isInQuietHours(c.start(), c.end()), c.why());
                        }))
                .toList();
    }
}
