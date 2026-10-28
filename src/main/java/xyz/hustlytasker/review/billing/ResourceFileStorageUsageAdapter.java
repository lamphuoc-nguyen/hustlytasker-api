package xyz.hustlytasker.review.billing;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import xyz.hustlytasker.billing.service.ProfileStorageUsagePort;
import java.util.Collection;
import java.util.Map;

/** One immutable blob is charged once, regardless of how many tasks refer to it. Pending bytes are reserved. */
@Component
@RequiredArgsConstructor
public class ResourceFileStorageUsageAdapter implements ProfileStorageUsagePort {
    private final NamedParameterJdbcTemplate db;
    @Override public long liveBytes(Collection<String> profiles) {
        if(profiles.isEmpty())return 0;
        return db.queryForObject("SELECT coalesce(sum(\"sizeBytes\"),0) FROM \"ResourceFile\" WHERE \"profileId\" IN (:ids) AND (status='READY' OR status='PENDING' AND \"expiresAt\">CURRENT_TIMESTAMP)",Map.of("ids",profiles),Long.class);
    }
}
