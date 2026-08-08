package xyz.hustlytasker.user.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.user.service.UserService;

@Slf4j
@Service
@RequiredArgsConstructor // Tự động inject UserRepository thông qua constructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;

    @Override
    public User getUserByUsername(String username) {
        log.info("Fetching user by username: {}", username);

        // Tìm trong DB, nếu không thấy thì ném lỗi chuẩn của hệ thống common đã định nghĩa
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
    }

    @Override
    public java.util.Optional<User> findById(String id) {
        return userRepository.findById(id);
    }

    @Override
    public java.util.Optional<User> findByEmail(String email) {
        return userRepository.findByEmail(email);
    }

    @Override
    public java.util.Optional<User> findByUsername(String username) {
        return userRepository.findByUsername(username);
    }

    @Override
    public java.util.Optional<User> findByGoogleId(String googleId) {
        return userRepository.findByGoogleId(googleId);
    }

    @Override
    public User save(User user) {
        return userRepository.save(user);
    }
}