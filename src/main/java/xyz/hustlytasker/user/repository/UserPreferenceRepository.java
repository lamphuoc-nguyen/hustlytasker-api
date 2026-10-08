package xyz.hustlytasker.user.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.user.entity.UserPreference;

@Repository
public interface UserPreferenceRepository extends JpaRepository<UserPreference, String> {

    /** Upsert, not save: the primary key is assigned, so two tabs saving for the first time would collide. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO "UserPreference" ("userId", "defaultProjectView", "createdAt", "updatedAt")
            VALUES (:userId, :defaultProjectView, now(), now())
            ON CONFLICT ("userId") DO UPDATE
                SET "defaultProjectView" = :defaultProjectView, "updatedAt" = now()
            """)
    void upsertDefaultProjectView(@Param("userId") String userId,
                                  @Param("defaultProjectView") String defaultProjectView);
}
