package xyz.hustlytasker.tenant.access.service.impl;

import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Expands stored project ids the way {@code TaskServiceImpl.clientScope} does (SPEC.md §2.1.1): an id of the workspace's
 * profile covers itself and, for a root client, its ACTIVE sub-clients. An id of another profile (or a missing one)
 * contributes nothing. Sub-clients are read live, so a project added under a brand later is covered without a write.
 *
 * <p>One instance per resolution (per request): it memoises the client rows and the profile's sub-client list it read.
 */
final class ClientScopeExpander {

    private static final String ACTIVE = "ACTIVE";

    private final ClientRepository clientRepository;
    private final String profileId;
    private final Map<Integer, Client> clients = new HashMap<>();
    private Map<Integer, List<Integer>> activeChildrenByParent;

    ClientScopeExpander(ClientRepository clientRepository, String profileId) {
        this.clientRepository = clientRepository;
        this.profileId = profileId;
    }

    /** The expanded set (never null; empty when nothing of the list belongs to the profile). */
    Set<Integer> expand(Collection<Integer> rawIds) {
        Set<Integer> result = new LinkedHashSet<>();
        if (rawIds == null || rawIds.isEmpty() || profileId == null) {
            return result;
        }
        load(rawIds);
        for (Integer id : rawIds) {
            Client client = clients.get(id);
            if (client == null || !profileId.equals(client.getProfileId())) {
                continue;
            }
            result.add(client.getId());
            if (client.getParentId() == null) {
                result.addAll(childrenByParent().getOrDefault(client.getId(), List.of()));
            }
        }
        return result;
    }

    /** True when every id names a client of the workspace's profile (the write-side 1611 check). */
    boolean allInProfile(Collection<Integer> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return true;
        }
        if (profileId == null || rawIds.stream().anyMatch(Objects::isNull)) {
            return false;
        }
        load(rawIds);
        return rawIds.stream().allMatch(id -> {
            Client client = clients.get(id);
            return client != null && profileId.equals(client.getProfileId()) && client.getDeletedAt() == null;
        });
    }

    private void load(Collection<Integer> ids) {
        List<Integer> missing = ids.stream().filter(Objects::nonNull).filter(id -> !clients.containsKey(id)).distinct().toList();
        if (missing.isEmpty()) {
            return;
        }
        clientRepository.findAllById(missing).forEach(c -> clients.put(c.getId(), c));
    }

    private Map<Integer, List<Integer>> childrenByParent() {
        if (activeChildrenByParent == null) {
            activeChildrenByParent = new HashMap<>();
            for (Client child : clientRepository.findByProfileIdAndParentIdIsNotNullAndStatus(profileId, ACTIVE)) {
                activeChildrenByParent.computeIfAbsent(child.getParentId(), k -> new ArrayList<>()).add(child.getId());
            }
        }
        return activeChildrenByParent;
    }
}
