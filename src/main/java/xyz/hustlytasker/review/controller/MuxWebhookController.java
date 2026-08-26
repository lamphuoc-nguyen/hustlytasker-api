package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.review.media.MuxSignatureVerifier;
import xyz.hustlytasker.review.service.ReviewPipelineService;

import java.util.Map;

/**
 * Cửa Mux gọi vào (sequence #39-44).
 *
 * <p><b>Ba chi tiết bắt buộc, mỗi cái đều từng là bug ở đâu đó:</b>
 * <ol>
 *   <li><b>{@code @RequestBody String}, KHÔNG phải DTO.</b> Chữ ký HMAC được tính trên đúng từng byte
 *       của body; để Spring parse thành object rồi serialize lại là đổi thứ tự khoá và khoảng trắng,
 *       và chữ ký sẽ luôn sai theo cách rất khó nhìn ra.</li>
 *   <li><b>Path này phải nằm trong CẢ {@code publicPaths} LẪN {@code csrf.ignoringRequestMatchers}</b>
 *       của SecurityConfig. Thiếu vế CSRF thì Mux ăn 403 rỗng, và người debug sẽ đi tìm lỗi ở tầng
 *       webhook — đúng cái bẫy mà {@code testJwtTampering_algNone} của F01 đã dính suốt một thời gian
 *       dài (nó tưởng đang test JWT, thực ra đang test CSRF).</li>
 *   <li><b>Trả 200 NGAY sau khi ghi sổ.</b> Mux coi mọi response chậm/lỗi là thất bại và retry. Xử lý
 *       đồng bộ trong request này nghĩa là mỗi lần một bước phụ chậm đi, ta tự tạo ra một cơn bão
 *       retry.</li>
 * </ol>
 *
 * <p>Trả 401 khi chữ ký sai là CỐ Ý và đúng với Mux: nó sẽ thử lại, nên một lỗi cấu hình secret tạm
 * thời không làm mất sự kiện.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@Tag(name = "Mux Webhook", description = "F06 E1: nhận video.asset.ready / video.asset.errored từ Mux")
public class MuxWebhookController {

    public static final String WEBHOOK_PATH = "/api/v1/webhooks/mux";
    private static final String SIGNATURE_HEADER = "Mux-Signature";

    private final MuxSignatureVerifier signatureVerifier;
    private final ReviewPipelineService pipelineService;

    @PostMapping(WEBHOOK_PATH)
    @Operation(summary = "F06 E1: webhook của Mux. Xác minh Mux-Signature (HMAC-SHA256, lệch quá 5 phút ⇒ 401), "
            + "ghi sổ WebhookEvent (trùng id ⇒ ack, không xử lý lại), rồi trả 200 ngay.")
    public ResponseEntity<Map<String, Object>> receive(
            // required = false: endpoint này công khai, nên một POST rỗng (scanner, health check,
            // ai đó gõ nhầm) phải rơi vào nhánh 401 như mọi chữ ký hỏng khác. Để `required = true`
            // thì Spring ném HttpMessageNotReadableException TRƯỚC khi verifier được gọi, và ta trả
            // 500 kèm stack trace vào log cho một request rác — phát hiện 2026-08-25 ngay phút đầu
            // dựng tunnel công khai. isValid() đã coi rawBody null là không hợp lệ.
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = SIGNATURE_HEADER, required = false) String signature
    ) {
        if (!signatureVerifier.isValid(rawBody, signature)) {
            log.warn("F06: từ chối webhook Mux vì chữ ký không hợp lệ hoặc quá hạn");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("ok", false, "reason", "invalid_signature"));
        }
        boolean isNew = pipelineService.recordWebhook(rawBody);
        return ResponseEntity.ok(Map.of("ok", true, "processed", isNew));
    }
}
