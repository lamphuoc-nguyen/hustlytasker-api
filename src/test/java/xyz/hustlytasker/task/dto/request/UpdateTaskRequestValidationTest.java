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
 * Cùng rule "tiền không được âm" của F04-11, đo ở path thứ ba: đường sửa task
 * ({@code PATCH /tasks/{taskId}}). B1 chặn bằng {@code @DecimalMin} trên {@code CreateTaskRequest},
 * B2 chặn bằng {@code TaskServiceImpl.validateRow} — đường sửa task được build sau cả hai (2026-08-18)
 * nên thừa hưởng đúng khoảng trống rule × path mà F04-11 vừa vá xong ở luồng tạo đơn.
 */
class UpdateTaskRequestValidationTest {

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

    private UpdateTaskRequest.UpdateTaskRequestBuilder validBase() {
        return UpdateTaskRequest.builder().version(1);
    }

    @Test
    void negativeValueIsRejected() {
        Set<ConstraintViolation<UpdateTaskRequest>> violations =
                validator.validate(validBase().value(new BigDecimal("-1")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("value")));
    }

    @Test
    void negativeJobPriceUsdIsRejected() {
        Set<ConstraintViolation<UpdateTaskRequest>> violations =
                validator.validate(validBase().jobPriceUSD(new BigDecimal("-0.01")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("jobPriceUSD")));
    }

    @Test
    void negativeWageVndIsRejected() {
        Set<ConstraintViolation<UpdateTaskRequest>> violations =
                validator.validate(validBase().wageVND(new BigDecimal("-1")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("wageVND")));
    }

    @Test
    void negativeExchangeRateIsRejected() {
        Set<ConstraintViolation<UpdateTaskRequest>> violations =
                validator.validate(validBase().exchangeRate(new BigDecimal("-1")).build());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("exchangeRate")));
    }

    /**
     * null phải luôn hợp lệ ở DTO này — đó chính là ngữ nghĩa "không sửa field đó" của partial update,
     * nên ràng buộc tiền âm không được vô tình biến thành ràng buộc bắt buộc.
     */
    @Test
    void zeroAndNullAreBothAllowed() {
        Set<ConstraintViolation<UpdateTaskRequest>> violations = validator.validate(validBase()
                .value(BigDecimal.ZERO).jobPriceUSD(null).wageVND(BigDecimal.ZERO).exchangeRate(null)
                .build());
        assertFalse(violations.stream().anyMatch(v -> Set.of("value", "jobPriceUSD", "wageVND", "exchangeRate")
                .contains(v.getPropertyPath().toString())));
    }
}
