package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV E6 — khách đang xem có nhận thư về asset này không. {@code subscribed} chỉ {@code true} khi đã xác minh PIN và chưa
 * huỷ; dòng đang chờ PIN (F08 D1) là CHƯA đăng ký.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestNotificationStatusResponse {

    private String assetId;
    private String email;
    private boolean subscribed;
}
