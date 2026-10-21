package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;
import xyz.hustlytasker.review.dto.response.ShareContentResponse;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * UX core-flow D13 — a client (the portal, {@code /share/{token}}) and a guest on the client review link ({@code /r/}) never
 * receive a staff member, so they never receive the removed-member marker either: no field of those payloads, at any depth
 * of their own types, names an assignee, a Manager, an editor or the D13 marker. The staff task payloads carry the marker;
 * these do not and must not start to.
 */
class ClientPayloadCarriesNoPeopleTest {

    private static final List<String> PEOPLE = List.of("assignee", "manager", "editor", "removed", "assignedby", "uploader");

    @Test
    void thePortalSnapshotAndTheReviewLinkNameNoStaffMember() {
        List<String> offending = new ArrayList<>();
        scan(PortalSnapshotResponse.class, offending);
        scan(ShareContentResponse.class, offending);
        assertEquals(List.of(), offending);
    }

    /** The type's own fields, then every nested type it declares (the payload's cards, assets, versions...). */
    private static void scan(Class<?> type, List<String> offending) {
        for (Field field : type.getDeclaredFields()) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if (!field.isSynthetic() && PEOPLE.stream().anyMatch(name::contains)) {
                offending.add(type.getSimpleName() + "." + field.getName());
            }
        }
        Arrays.stream(type.getDeclaredClasses()).forEach(nested -> scan(nested, offending));
    }
}
