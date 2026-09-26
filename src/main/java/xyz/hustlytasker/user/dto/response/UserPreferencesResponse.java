package xyz.hustlytasker.user.dto.response;

/** {@code GET/PUT /api/v1/users/me/preferences}. Null {@code defaultProjectView} = the page's own default. */
public record UserPreferencesResponse(String defaultProjectView) {
}
