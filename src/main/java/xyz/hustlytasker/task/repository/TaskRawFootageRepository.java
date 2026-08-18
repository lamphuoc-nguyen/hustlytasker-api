package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.TaskRawFootage;

import java.util.Optional;

@Repository
public interface TaskRawFootageRepository extends JpaRepository<TaskRawFootage, String> {

    // Quan hệ 1-1 (UNIQUE INDEX "TaskRawFootage_taskId_key" ở DB) — B3 upsert: findByTaskId trước,
    // có thì update field rồi save(), không có thì tạo mới. Không cần CAS riêng cho bảng này (A4 chỉ
    // áp cho Task.version, TaskRawFootage không có cột version).
    Optional<TaskRawFootage> findByTaskId(String taskId);
}
