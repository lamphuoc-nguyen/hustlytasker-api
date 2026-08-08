package xyz.hustlytasker.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.user.dto.response.UserResponse;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.service.UserService;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@Tag(name = "User API", description = "Các API quản lý thông tin người dùng")
public class UserController {

    private final UserService userService;

    @GetMapping("/{username}")
    @Operation(summary = "Lấy thông tin user theo username")
    public ResponseEntity<ApiResponse<UserResponse>> getUserByUsername(@PathVariable String username) {
        // 1. Gọi Service lấy User entity từ DB
        User user = userService.getUserByUsername(username);

        // 2. Chuyển sang DTO để che giấu mật khẩu
        UserResponse responseData = UserResponse.fromEntity(user);

        // 3. Bọc vào format chuẩn của ApiResponse và trả về HTTP 200 OK
        return ResponseEntity.ok(ApiResponse.success(responseData));
    }
}