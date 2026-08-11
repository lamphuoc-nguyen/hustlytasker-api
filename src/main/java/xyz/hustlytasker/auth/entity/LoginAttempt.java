package xyz.hustlytasker.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"LoginAttempt\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LoginAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    // Nullable + ON DELETE SET NULL: vẫn phải log được attempt khi user_not_found
    // (không có userId để gắn) hoặc khi user bị xoá sau này.
    @Column(name = "\"userId\"", columnDefinition = "text")
    private String userId;

    @Column(name = "\"emailTried\"", nullable = false, columnDefinition = "text")
    private String emailTried;

    @Column(name = "\"ipAddress\"", columnDefinition = "text")
    private String ipAddress;

    @Column(name = "\"userAgent\"", columnDefinition = "text")
    private String userAgent;

    @Column(name = "success", nullable = false)
    private Boolean success;

    @Column(name = "\"failReason\"", columnDefinition = "text")
    private String failReason;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
