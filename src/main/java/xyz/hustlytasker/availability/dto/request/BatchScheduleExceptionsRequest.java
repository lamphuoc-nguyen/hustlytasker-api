package xyz.hustlytasker.availability.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * P1 MỤC 4 (PROMPT_P_REMAINING.md, chốt 2026-09-08) — thân của {@code POST .../exceptions/batch}.
 *
 * <p>Trước đây controller nhận thẳng {@code List<BatchScheduleExceptionRequest>} làm {@code @RequestBody}.
 * {@code @Valid} trên một {@code List} ở vị trí gốc <b>không cascade</b> xuống từng phần tử — Spring gọi
 * {@code Validator.validate(target)} với {@code target} là chính cái List, và Bean Validation không có
 * field/type-use nào để bám vào cascade từ đó. Kết quả: một phần tử thiếu {@code date}/{@code startTime}
 * vẫn lọt qua {@code @NotNull}/{@code @NotBlank} khai trên {@link BatchScheduleExceptionRequest} và rơi
 * thẳng xuống tầng service. Bọc lại trong một field {@code @Valid List<...>} là cách duy nhất cascade hoạt
 * động qua {@code WebDataBinder} — đúng khuôn {@code TrackEventsRequest} (P4 F1) đã dùng cho vấn đề y hệt.
 *
 * <p><b>Trần lô {@code @Size(max = 50)}</b>: bản cũ không có trần nào — một request là một vòng lặp ghi
 * không giới hạn xuống {@code ScheduleException}. Lấy nguyên con số P4 đã dùng cho {@code TrackEventsRequest}
 * (chống lạm dụng, không phải nhịp dùng thật — không ai tạo quá vài ngoại lệ lịch một lượt).
 *
 * <p>⚠️ Đổi định dạng thân request từ mảng trần {@code [...]} sang object {@code {"exceptions": [...]}} —
 * đây là thay đổi hợp đồng API có chủ đích, không tương thích ngược với client cũ gửi mảng trần.
 */
public record BatchScheduleExceptionsRequest(
    @NotNull
    @NotEmpty(message = "Lô ngoại lệ lịch không được rỗng")
    @Size(max = 50, message = "Mỗi lô tối đa 50 ngoại lệ lịch")
    @Valid
    List<BatchScheduleExceptionRequest> exceptions
) {}
