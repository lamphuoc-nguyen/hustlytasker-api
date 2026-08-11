package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface WorkspaceRepository extends JpaRepository<Workspace, String> {

    List<Workspace> findByProfileIdAndStatus(String profileId, WorkspaceStatus status);

    List<Workspace> findByProfileIdAndStatusOrderByCreatedAtDesc(String profileId, WorkspaceStatus status);

    // F2: quét workspace đã hết cửa sổ khôi phục 30 ngày để hard-delete.
    List<Workspace> findByStatusAndHardDeleteAfterBefore(WorkspaceStatus status, LocalDateTime time);
}
