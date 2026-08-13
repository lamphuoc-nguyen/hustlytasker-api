package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.request.CreateProfileRequest;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.response.ProfileMemberResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileResponse;
import xyz.hustlytasker.tenant.dto.response.SelectProfileResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;

import java.util.List;

public interface ProfileService {

    ProfileResponse createProfile(String userId, CreateProfileRequest request);

    List<ProfileResponse> getMyProfiles(String userId);

    List<WorkspaceResponse> getProfileWorkspaces(String userId, String profileId);

    SelectProfileResponse selectProfile(String userId, String role, Integer sessionVersion, String profileId);

    WorkspaceResponse createWorkspace(String userId, String profileId, CreateWorkspaceRequest request);

    List<WorkspaceResponse> getWorkspaceTrash(String userId, String profileId);

    // B4: roster của Profile (dựa trên ProfileAccess — nguồn sự thật cho "ai có quyền vào Profile này",
    // không phải aggregate WorkspaceMember, xem giải thích trong F03_MEMBERSHIP_INVITE_CHECKLIST.md A4/B4).
    List<ProfileMemberResponse> getProfileMembers(String userId, String profileId);
}
