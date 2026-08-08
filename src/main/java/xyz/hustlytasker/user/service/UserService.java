package xyz.hustlytasker.user.service;

import xyz.hustlytasker.user.entity.User;
import java.util.Optional;

public interface UserService {

    // Khai báo hàm tìm user theo username
    User getUserByUsername(String username);

    Optional<User> findById(String id);
    Optional<User> findByEmail(String email);
    Optional<User> findByUsername(String username);
    Optional<User> findByGoogleId(String googleId);
    User save(User user);

}