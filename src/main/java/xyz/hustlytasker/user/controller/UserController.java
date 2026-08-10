package xyz.hustlytasker.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.user.dto.response.UserPublicResponse;
import xyz.hustlytasker.user.dto.response.UserResponse;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.service.UserService;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@Tag(name = "User API", description = "Các API quản lý thông tin người dùng")
public class UserController {

    private final UserService userService;

    @GetMapping("/me")
    @Operation(summary = "Lấy thông tin đầy đủ của chính user đang đăng nhập")
    public ResponseEntity<ApiResponse<UserResponse>> getCurrentUser(@AuthenticationPrincipal CustomUserDetails userDetails) {
        UserResponse responseData = UserResponse.fromEntity(userDetails.getUser());
        return ResponseEntity.ok(ApiResponse.success(responseData));
    }

    @GetMapping("/{username}")
    @Operation(summary = "Lấy thông tin công khai của user theo username")
    public ResponseEntity<ApiResponse<UserPublicResponse>> getUserByUsername(@PathVariable String username) {
        // Chỉ trả về thông tin công khai (không email/role) — tránh IDOR/enumeration
        // qua endpoint này. Muốn xem đầy đủ thông tin của chính mình thì dùng /me.
        User user = userService.getUserByUsername(username);
        UserPublicResponse responseData = UserPublicResponse.fromEntity(user);
        return ResponseEntity.ok(ApiResponse.success(responseData));
    }
}