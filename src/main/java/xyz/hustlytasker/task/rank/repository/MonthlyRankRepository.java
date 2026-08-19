package xyz.hustlytasker.task.rank.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.rank.entity.MonthlyRank;

import java.util.Optional;

// A7 stopgap — cùng module task (không NamedInterface riêng, xem MonthlyRank.java), chỉ đọc.
// TODO(F13): di dời sang module payroll.
@Repository
public interface MonthlyRankRepository extends JpaRepository<MonthlyRank, String> {

    // C1 (message #26-27): bản ghi rank gần nhất của assignee trong workspace, để chặn Rank D.
    Optional<MonthlyRank> findFirstByUserIdAndWorkspaceIdOrderByYearDescMonthDesc(String userId, String workspaceId);
}
