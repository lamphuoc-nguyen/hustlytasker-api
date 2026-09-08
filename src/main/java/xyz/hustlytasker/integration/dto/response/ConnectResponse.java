package xyz.hustlytasker.integration.dto.response;

/** Trả về cho SPA — SPA tự điều hướng trình duyệt tới {@code authorizationUrl}. */
public record ConnectResponse(String authorizationUrl) {
}
