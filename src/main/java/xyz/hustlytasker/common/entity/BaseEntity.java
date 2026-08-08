package xyz.hustlytasker.common.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Getter
@Setter
@MappedSuperclass // Báo cho Hibernate biết đây là class cha, các Entity khác sẽ kế thừa nó
@EntityListeners(AuditingEntityListener.class) // Lắng nghe các sự kiện INSERT/UPDATE để tự điền thời gian
public abstract class BaseEntity {

    @CreatedDate
    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "\"updatedAt\"")
    private LocalDateTime updatedAt;
}