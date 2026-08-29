package xyz.hustlytasker.portal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * F11 · dấu mốc "đã đọc" của một NHÂN VIÊN trên feed bình luận của một {@link xyz.hustlytasker.task.entity.Task}.
 * Đối chiếu {@code V1__baseline.sql:1609}. Bảng có sẵn từ baseline, chưa từng có code Java nào map trước F11.
 *
 * <p>Một dòng cho mỗi cặp {@code (userId, taskId)} — {@code markTaskCommentsRead} upsert
 * {@code lastReadAt = now()}; không có dòng nghĩa là user chưa từng đọc feed của task đó (unread = tất cả).
 * Không có FK ở DB (cùng kỷ luật khoá thô của {@code portal}, xem javadoc package-info) nên cả hai cột đều là
 * {@code text} tự do.
 */
@Entity
@Table(name = "\"TaskCommentReadState\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskCommentReadState {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"taskId\"", nullable = false, columnDefinition = "text")
    private String taskId;

    @Builder.Default
    @Column(name = "\"lastReadAt\"", nullable = false)
    private LocalDateTime lastReadAt = LocalDateTime.now();
}
