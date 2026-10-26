package xyz.hustlytasker.task.dto.request;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F04-11 — luồng batch ({@code TaskServiceImpl.validateRow}) đã chặn tiền âm cho
 * {@code value}/{@code jobPriceUSD}/{@code wageVND}/{@code exchangeRate} từ Giai đoạn B, nhưng luồng
 * tạo đơn thì không — cùng một rule, thiếu ở một path là đúng dạng lỗi rule × path của dự án. Vá bằng
 * {@code @DecimalMin(0)} trên {@code CreateTaskRequest}, pin lại ở đây thay vì chỉ tin annotation
 * đứng đó là đủ.
 *
 * <p>Kèm luôn trần độ dài title của {@code CreateTaskBatchRequest.Row}: cùng một rule "title tối đa
 * 500 ký tự" nhưng trước đây chỉ {@code CreateTaskRequest} có {@code @Size} — 2 đường tạo Task không
 * được mang 2 giới hạn khác nhau.
 */
class CreateTaskRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private CreateTaskRequest.CreateTaskRequestBuilder validBase() {
        return CreateTaskRequest.builder().title("Dựng video A");
    }

    @Test
    void negativeValueIsRejected() {
        Set<ConstraintViolation<CreateTaskRequest>> violations =
                validator.validate(validBase().value(new BigDecimal("-1")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("value")));
    }

    @Test
    void negativeJobPriceUsdIsRejected() {
        Set<ConstraintViolation<CreateTaskRequest>> violations =
                validator.validate(validBase().jobPriceUSD(new BigDecimal("-0.01")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("jobPriceUSD")));
    }

    @Test
    void negativeWageVndIsRejected() {
        Set<ConstraintViolation<CreateTaskRequest>> violations =
                validator.validate(validBase().wageVND(new BigDecimal("-1")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("wageVND")));
    }

    @Test
    void negativeExchangeRateIsRejected() {
        Set<ConstraintViolation<CreateTaskRequest>> violations =
                validator.validate(validBase().exchangeRate(new BigDecimal("-1")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("exchangeRate")));
    }

    @Test
    void batchRowTitleOverFiveHundredCharsIsRejected() {
        CreateTaskBatchRequest.Row row = CreateTaskBatchRequest.Row.builder()
                .title("x".repeat(501))
                .build();
        Set<ConstraintViolation<CreateTaskBatchRequest.Row>> violations = validator.validate(row);
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("title")));
    }

    @Test
    void batchRowTitleAtTheLimitIsAccepted() {
        CreateTaskBatchRequest.Row row = CreateTaskBatchRequest.Row.builder()
                .title("x".repeat(500))
                .build();
        Set<ConstraintViolation<CreateTaskBatchRequest.Row>> violations = validator.validate(row);
        assertFalse(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("title")));
    }

    // ---- Bulk-create currency: clientPrice / editorAmount carry UpdateTaskPricingRequest's own rules ----------------------

    private boolean rejects(CreateTaskRequest request, String field) {
        return validator.validate(request).stream().anyMatch(v -> v.getPropertyPath().toString().equals(field));
    }

    @Test
    void negativeCurrencyAmountsAreRejected() {
        assertTrue(rejects(validBase().clientPrice(new BigDecimal("-0.01")).build(), "clientPrice"));
        assertTrue(rejects(validBase().editorAmount(new BigDecimal("-1")).build(), "editorAmount"));
    }

    @Test
    void currencyAmountsWithThreeDecimalsAreRejected() {
        assertTrue(rejects(validBase().clientPrice(new BigDecimal("1.005")).build(), "clientPrice"));
        assertTrue(rejects(validBase().editorAmount(new BigDecimal("40.125")).build(), "editorAmount"));
    }

    @Test
    void currencyAmountsWithSixteenIntegerDigitsAreRejected() {
        assertTrue(rejects(validBase().clientPrice(new BigDecimal("1234567890123456")).build(), "clientPrice"));
        assertTrue(rejects(validBase().editorAmount(new BigDecimal("1234567890123456")).build(), "editorAmount"));
    }

    @Test
    void validCurrencyAmountsAndNullPass() {
        CreateTaskRequest ok = validBase().clientCurrency("EUR").clientPrice(new BigDecimal("999999999999999.99"))
                .editorCurrency("USD").editorAmount(new BigDecimal("40.5")).build();
        assertFalse(rejects(ok, "clientPrice"));
        assertFalse(rejects(ok, "editorAmount"));
        CreateTaskRequest zero = validBase().clientPrice(BigDecimal.ZERO).editorAmount(BigDecimal.ZERO).build();
        assertFalse(rejects(zero, "clientPrice"));
        assertFalse(rejects(zero, "editorAmount"));
        assertTrue(validator.validate(validBase().build()).isEmpty(), "no currency fields at all = nothing to check");
    }

    @Test
    void zeroAndNullAreBothAllowed() {
        Set<ConstraintViolation<CreateTaskRequest>> violations = validator.validate(validBase()
                .value(BigDecimal.ZERO).jobPriceUSD(null).wageVND(BigDecimal.ZERO).exchangeRate(null)
                .build());
        assertFalse(violations.stream().anyMatch(v -> Set.of("value", "jobPriceUSD", "wageVND", "exchangeRate")
                .contains(v.getPropertyPath().toString())));
    }
}
