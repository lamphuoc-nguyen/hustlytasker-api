package xyz.hustlytasker.user.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.user.dto.request.SaveUserPreferencesRequest;
import xyz.hustlytasker.user.dto.response.UserPreferencesResponse;
import xyz.hustlytasker.user.entity.UserPreference;
import xyz.hustlytasker.user.repository.UserPreferenceRepository;
import xyz.hustlytasker.user.service.UserPreferencesService;

@Service
@RequiredArgsConstructor
public class UserPreferencesServiceImpl implements UserPreferencesService {

    private final UserPreferenceRepository preferenceRepository;

    @Override
    @Transactional(readOnly = true)
    public UserPreferencesResponse getMyPreferences(String callerUserId) {
        return new UserPreferencesResponse(preferenceRepository.findById(callerUserId)
                .map(UserPreference::getDefaultProjectView)
                .orElse(null));
    }

    @Override
    @Transactional
    public UserPreferencesResponse saveMyPreferences(String callerUserId, SaveUserPreferencesRequest request) {
        String view = request.getDefaultProjectView() == null || request.getDefaultProjectView().isBlank()
                ? null : request.getDefaultProjectView();
        preferenceRepository.upsertDefaultProjectView(callerUserId, view);
        return new UserPreferencesResponse(view);
    }
}
