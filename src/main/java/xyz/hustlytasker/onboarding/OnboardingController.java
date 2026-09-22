package xyz.hustlytasker.onboarding;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;

@RestController
@RequiredArgsConstructor
@Tag(name = "Onboarding API", description = "VX-E02 — the getting-started checklist, from real work")
public class OnboardingController {

    private final OnboardingService onboardingService;

    @GetMapping("/api/v1/profiles/{profileId}/onboarding")
    @Operation(summary = "Which of the four first steps the agency has done (team only)")
    public ResponseEntity<ApiResponse<OnboardingProgress>> progress(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(onboardingService.progress(userId, profileId)));
    }
}
