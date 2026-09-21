package xyz.hustlytasker.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.notification.entity.AgencyNotificationDefault;

import java.util.List;
import java.util.Optional;

/** VX-E18. Every query carries {@code profileId}. */
public interface AgencyNotificationDefaultRepository extends JpaRepository<AgencyNotificationDefault, String> {

    List<AgencyNotificationDefault> findByProfileId(String profileId);

    Optional<AgencyNotificationDefault> findByProfileIdAndEventAndChannel(String profileId, String event, String channel);
}
