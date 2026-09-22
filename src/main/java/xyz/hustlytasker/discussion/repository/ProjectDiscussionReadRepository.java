package xyz.hustlytasker.discussion.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.discussion.entity.ProjectDiscussionRead;

import java.util.Optional;

@Repository
public interface ProjectDiscussionReadRepository extends JpaRepository<ProjectDiscussionRead, String> {

    /** A project or client channel's read mark. */
    Optional<ProjectDiscussionRead> findByProfileIdAndClientIdAndAudienceAndUserId(String profileId, Integer clientId,
                                                                                   String audience, String userId);

    /** A direct message's read mark. */
    Optional<ProjectDiscussionRead> findByProfileIdAndDmKeyAndUserId(String profileId, String dmKey, String userId);
}
