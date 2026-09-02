package xyz.hustlytasker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * <h2>⚠️ {@code spring.task.scheduling.pool.size} ĐANG ĐƯỢC DỰA VÀO — đọc trước khi tăng nó (F16 D13)</h2>
 * Không có khoá đó trong bất kỳ file cấu hình nào và không có bean {@code SchedulingConfigurer} nào, nên
 * pool giữ nguyên mặc định của Spring: <b>1 thread</b>. Toàn bộ cron của dự án chạy <b>tuần tự</b> trên
 * đúng thread đó.
 *
 * <p><b>Đó không phải một chi tiết tình cờ — nó là tiền đề của một quyết định khác.</b> F16 D2 kết luận
 * mọi sweep của dự án <b>không cần lock nào cả</b> (không ShedLock, không advisory lock), vì chúng idempotent
 * và vì một job không thể chồng lên CHÍNH NÓ. Vế thứ hai đúng <b>chỉ vì</b> pool bằng 1. Tăng pool sẽ
 * <b>ÂM THẦM vô hiệu hoá câu trả lời của D2</b>: không test nào đỏ, không lỗi nào được ném, chỉ là từ hôm đó
 * hai lượt của cùng một sweep có thể gặp nhau.
 *
 * <p>Muốn tăng thật thì phải quyết lại D2 trước, không phải sau. Xem {@code OPEN_ITEMS.md} <b>H20</b>
 * (và <b>H2</b>, mốc đa-instance) — cả hai đều trỏ về đây.
 *
 * <p>Rủi ro còn lại của việc GIỮ pool bằng 1, ghi ra cho đủ hai chiều: một sweep chạy lâu sẽ chặn
 * {@code ReviewUploadJanitor.reconcileStuckProcessingVersions} (nhịp 10 phút, độ trễ người dùng cảm
 * nhận được). Hôm nay không xảy ra được — mọi sweep là {@code DELETE} hoặc {@code SELECT}, và purge của
 * D9 không gọi mạng khi còn dry-run. Nó trở thành rủi ro thật đúng ngày H16 bật xoá thật, và H20 ghi
 * điều đó thành một điều kiện phải quyết cùng lúc.
 */
@SpringBootApplication
@EnableScheduling
public class HustlytaskerApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(HustlytaskerApiApplication.class, args);
	}

}
