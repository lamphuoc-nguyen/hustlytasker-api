// Cùng package với NotificationDigestScheduler vì isInQuietHours là package-private ở đó.
package xyz.hustlytasker.notification.scheduler;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.hustlytasker.notification.QuietHoursCases;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * F12 Giai đoạn D — bản song sinh của
 * {@code xyz.hustlytasker.notification.service.impl.NotificationEmailGateQuietHoursTest}, chạy ĐÚNG
 * cùng một bảng {@link QuietHoursCases} qua bản cài {@code isInQuietHours} của CRON DIGEST.
 *
 * <p>Hai file test gần như giống hệt nhau, và sự trùng lặp đó là CHỦ ĐÍCH — nó phản chiếu đúng sự trùng
 * lặp có chủ đích trong production code. Gộp hai test làm một sẽ chỉ kiểm được một trong hai bản cài,
 * tức bỏ đúng thứ cần kiểm: hai bản có nói cùng một điều hay không.
 */
class NotificationDigestQuietHoursTest {

    @TestFactory
    List<DynamicTest> quietHoursWindowMatchesTheSharedTable() {
        return QuietHoursCases.all().stream()
                .map(c -> DynamicTest.dynamicTest(
                        "digest: " + c.start() + "→" + c.end() + " lúc " + c.hourOfDay() + "h ⇒ "
                                + c.expected() + " (" + c.why() + ")",
                        () -> {
                            NotificationDigestScheduler scheduler = new NotificationDigestScheduler(
                                    null, null, null, null, null,
                                    QuietHoursCases.clockAtLocalHour(c.hourOfDay()), null);
                            ReflectionTestUtils.setField(scheduler, "quietHoursZone", QuietHoursCases.ZONE);

                            assertEquals(c.expected(), scheduler.isInQuietHours(c.start(), c.end()), c.why());
                        }))
                .toList();
    }
}
