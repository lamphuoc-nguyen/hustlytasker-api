package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * W5 review fix (V74) — a client's email opt-out belongs to the ADDRESS, per agency profile, not to one contact row.
 * {@code "ClientEmailOptOut"} is the source of truth; {@code ClientContact.emailUnsubscribedAt} is a copy the contact
 * service keeps in step, so every reader ({@link ClientContactLinks#channels}, the Share dialog, the recipient directory)
 * keeps reading the contact row as before:
 * <ul>
 *   <li>Unsubscribe records the address here and marks EVERY contact of the profile with that address — conditional
 *       UPDATEs that only ever set the stamp, so no concurrent save of the contact can write a stale "not opted out" back.</li>
 *   <li>Creating a contact, or giving one an address, copies the opt-out from here: editing the address away and back,
 *       archiving and re-creating the contact, or a second contact with the same address all stay opted out.</li>
 * </ul>
 * Nothing deletes a row: only the person can opt out, and nothing here opts them back in.
 */
@Component
@RequiredArgsConstructor
class ClientEmailOptOuts {

    private final NamedParameterJdbcTemplate jdbc;

    /** When {@code email} opted out of this profile's client emails, if it did. {@code email} is normalised. */
    Optional<LocalDateTime> optedOutAt(String profileId, String email) {
        if (profileId == null || email == null) {
            return Optional.empty();
        }
        List<LocalDateTime> at = jdbc.query(
                "SELECT \"createdAt\" FROM \"ClientEmailOptOut\" WHERE \"profileId\" = :profileId AND email = :email",
                params(profileId, email), (rs, i) -> rs.getObject("createdAt", LocalDateTime.class));
        return at.stream().findFirst();
    }

    /**
     * The person behind {@code contactId} opted out: the address is suppressed for the profile (the first click's time
     * is kept) and every contact of the profile with it is marked. Returns the time that now applies.
     */
    LocalDateTime optOut(String profileId, String email, String contactId, LocalDateTime now) {
        jdbc.update("INSERT INTO \"ClientEmailOptOut\" (\"profileId\", email, \"contactId\", \"createdAt\") "
                        + "VALUES (:profileId, :email, :contactId, :now) ON CONFLICT (\"profileId\", email) DO NOTHING",
                params(profileId, email).addValue("contactId", contactId, Types.VARCHAR).addValue("now", now, Types.TIMESTAMP));
        LocalDateTime at = optedOutAt(profileId, email).orElse(now);
        jdbc.update("UPDATE \"ClientContact\" SET \"emailUnsubscribedAt\" = :at "
                        + "WHERE \"profileId\" = :profileId AND email = :email AND \"emailUnsubscribedAt\" IS NULL",
                params(profileId, email).addValue("at", at, Types.TIMESTAMP));
        return at;
    }

    /** A contact without an address opted out (its link was in an older email): only its own row is marked. */
    void markContact(String contactId, LocalDateTime now) {
        jdbc.update("UPDATE \"ClientContact\" SET \"emailUnsubscribedAt\" = :now "
                        + "WHERE id = :id AND \"emailUnsubscribedAt\" IS NULL",
                new MapSqlParameterSource().addValue("id", contactId, Types.VARCHAR).addValue("now", now, Types.TIMESTAMP));
    }

    private static MapSqlParameterSource params(String profileId, String email) {
        return new MapSqlParameterSource()
                .addValue("profileId", profileId, Types.VARCHAR)
                .addValue("email", email, Types.VARCHAR);
    }
}
