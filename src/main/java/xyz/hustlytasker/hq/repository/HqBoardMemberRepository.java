package xyz.hustlytasker.hq.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.hq.entity.HqBoardMember;

import java.util.Collection;
import java.util.List;

@Repository
public interface HqBoardMemberRepository extends JpaRepository<HqBoardMember, String> {

    List<HqBoardMember> findByProfileIdAndBoardId(String profileId, String boardId);

    List<HqBoardMember> findByProfileIdAndBoardIdIn(String profileId, Collection<String> boardIds);

    /** Every board this person is named on — one query for the whole HQ list. */
    List<HqBoardMember> findByProfileIdAndUserId(String profileId, String userId);

    boolean existsByBoardIdAndUserId(String boardId, String userId);

    void deleteByBoardIdAndUserIdIn(String boardId, Collection<String> userIds);

}
