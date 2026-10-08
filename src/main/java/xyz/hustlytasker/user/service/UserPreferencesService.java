package xyz.hustlytasker.user.service;

import xyz.hustlytasker.user.dto.request.SaveUserPreferencesRequest;
import xyz.hustlytasker.user.dto.response.UserPreferencesResponse;

/** VX-R02 — an account's own interface preferences. Personal: nobody else reads or sets them. */
public interface UserPreferencesService {

    UserPreferencesResponse getMyPreferences(String callerUserId);

    UserPreferencesResponse saveMyPreferences(String callerUserId, SaveUserPreferencesRequest request);
}
