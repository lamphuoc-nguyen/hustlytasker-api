package xyz.hustlytasker.review.service.impl;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.ProfileStorageUsagePort;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.response.StorageBreakdownResponse;
import xyz.hustlytasker.review.dto.response.StorageFileResponse;
import xyz.hustlytasker.review.dto.response.StorageFileSearchResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.CommentAttachmentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.StorageOverviewService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class StorageOverviewServiceImpl implements StorageOverviewService {

    static final int MAX_LIMIT = 200;
    static final String DELIVERABLE = "DELIVERABLE";
    static final String RAW_SOURCE = "RAW_SOURCE";

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final ReviewVersionRepository versionRepository;
    private final CommentAttachmentRepository attachmentRepository;
    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;
    private final ReviewProperties reviewProperties;
    /** HQ files (and any other agency-level storage) — through billing's port, so `review` never reads `hq`. */
    private final ObjectProvider<ProfileStorageUsagePort> profileStorageUsagePorts;
    private final EntityManager entityManager;

    @Override
    @Transactional(readOnly = true)
    public StorageBreakdownResponse breakdown(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        List<String> workspaces = workspaceRepository.findByProfileIdIn(List.of(workspace.getProfileId())).stream()
                .map(Workspace::getId).toList();

        long live = versionRepository.sumLiveBytesByWorkspaceIds(workspaces);
        long deliverables = versionRepository.sumCurrentDeliverableBytes(workspaces);
        long raw = versionRepository.sumCurrentRawBytes(workspaces);
        long old = versionRepository.sumOldVersionBytes(workspaces);
        long commentImages = attachmentRepository.sumBytesByWorkspaceIds(workspaces);
        long hq = profileStorageUsagePorts.orderedStream()
                .mapToLong(port -> port.liveBytes(List.of(workspace.getProfileId()))).sum();
        return new StorageBreakdownResponse(
                deliverables, raw, old, commentImages,
                Math.max(0, live - deliverables - raw - old),
                hq,
                versionRepository.sumTrashBytesByWorkspaceIds(workspaces),
                live + commentImages + hq,
                reviewProperties.getPurge().getTrashRetentionDays(),
                byBrand(workspaces));
    }

    /** Live bytes per brand: a project's files count towards the brand it sits under (Client.parentId). */
    private List<StorageBreakdownResponse.BrandUsage> byBrand(List<String> workspaces) {
        List<Object[]> rows = versionRepository.liveBytesByClientInWorkspaceIds(workspaces);
        Map<Integer, Client> clients = new HashMap<>();
        clientRepository.findAllById(rows.stream().map(r -> (String) r[0]).filter(Objects::nonNull)
                        .map(StorageOverviewServiceImpl::parseClientId).filter(Objects::nonNull).distinct().toList())
                .forEach(c -> clients.put(c.getId(), c));
        List<Integer> parents = clients.values().stream().map(Client::getParentId).filter(Objects::nonNull)
                .filter(id -> !clients.containsKey(id)).distinct().toList();
        clientRepository.findAllById(parents).forEach(c -> clients.put(c.getId(), c));

        Map<String, long[]> totals = new LinkedHashMap<>();
        for (Object[] row : rows) {
            Integer id = row[0] == null ? null : parseClientId((String) row[0]);
            Client client = id == null ? null : clients.get(id);
            Client brand = client != null && client.getParentId() != null && clients.containsKey(client.getParentId())
                    ? clients.get(client.getParentId()) : client;
            String key = brand == null ? "" : String.valueOf(brand.getId());
            long[] sum = totals.computeIfAbsent(key, k -> new long[2]);
            sum[0] += ((Number) row[1]).longValue();
            sum[1] += ((Number) row[2]).longValue();
        }
        return totals.entrySet().stream()
                .map(e -> e.getKey().isEmpty()
                        ? new StorageBreakdownResponse.BrandUsage(null, null, e.getValue()[0], e.getValue()[1])
                        : new StorageBreakdownResponse.BrandUsage(e.getKey(),
                                clients.get(Integer.valueOf(e.getKey())).getName(), e.getValue()[0], e.getValue()[1]))
                .sorted((x, y) -> Long.compare(y.bytes(), x.bytes()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public StorageFileSearchResponse search(String callerUserId, String workspaceId, String query, String category,
                                            String clientId, String mediaKind, Long minBytes, LocalDateTime since,
                                            String sort, int limit) {
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        int pageSize = Math.max(1, Math.min(limit, MAX_LIMIT));

        // Built from fixed fragments only — every user value is a bound parameter.
        StringBuilder jpql = new StringBuilder("""
                SELECT a, v FROM ReviewAsset a, ReviewVersion v
                 WHERE v.id = a.currentVersionId AND a.workspaceId = :workspaceId
                   AND a.deletedAt IS NULL AND v.deletedAt IS NULL""");
        Map<String, Object> params = new HashMap<>();
        params.put("workspaceId", workspaceId);
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            jpql.append(" AND lower(a.name) LIKE :q ESCAPE '\\'");
            params.put("q", "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        if (DELIVERABLE.equals(category)) {
            jpql.append(" AND a.taskId IS NOT NULL");
        } else if (RAW_SOURCE.equals(category)) {
            jpql.append(" AND a.taskId IS NULL");
        } else if (category != null && !category.isBlank()) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        if (clientId != null && !clientId.isBlank()) {
            jpql.append(" AND a.clientId = :clientId");
            params.put("clientId", clientId.trim());
        }
        if (mediaKind != null && !mediaKind.isBlank()) {
            try {
                params.put("kind", ReviewMediaKind.valueOf(mediaKind.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new AppException(ErrorCode.BAD_REQUEST);
            }
            jpql.append(" AND a.mediaKind = :kind");
        }
        if (minBytes != null && minBytes > 0) {
            jpql.append(" AND v.sizeBytes >= :minBytes");
            params.put("minBytes", minBytes);
        }
        if (since != null) {
            jpql.append(" AND v.createdAt >= :since");
            params.put("since", since);
        }
        jpql.append(switch (sort == null ? "size" : sort) {
            case "updated" -> " ORDER BY v.createdAt DESC, a.id";
            case "name" -> " ORDER BY lower(a.name) ASC, a.id";
            default -> " ORDER BY v.sizeBytes DESC NULLS LAST, a.id";
        });

        TypedQuery<Object[]> typed = entityManager.createQuery(jpql.toString(), Object[].class);
        params.forEach(typed::setParameter);
        List<Object[]> rows = typed.setMaxResults(pageSize + 1).getResultList();
        boolean truncated = rows.size() > pageSize;
        if (truncated) {
            rows = rows.subList(0, pageSize);
        }
        if (rows.isEmpty()) {
            return new StorageFileSearchResponse(List.of(), false);
        }

        List<ReviewAsset> assets = rows.stream().map(r -> (ReviewAsset) r[0]).toList();
        Map<String, Object[]> stats = versionRepository.liveStatsByAsset(workspaceId, assets.stream().map(ReviewAsset::getId).toList())
                .stream().collect(Collectors.toMap(r -> (String) r[0], Function.identity()));
        Map<String, String> clientNames = clientRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getClientId).filter(Objects::nonNull).distinct()
                        .map(StorageOverviewServiceImpl::parseClientId).filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(c -> String.valueOf(c.getId()), Client::getName));
        Map<String, String> taskTitles = taskRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getTaskId).filter(Objects::nonNull).distinct().toList()).stream()
                .filter(t -> workspaceId.equals(t.getWorkspaceId()))
                .collect(Collectors.toMap(Task::getId, Task::getTitle));

        List<StorageFileResponse> files = rows.stream().map(r -> {
            ReviewAsset a = (ReviewAsset) r[0];
            ReviewVersion v = (ReviewVersion) r[1];
            Object[] s = stats.get(a.getId());
            return new StorageFileResponse(
                    a.getId(), a.getName(), a.getMediaKind(),
                    a.getTaskId() == null ? RAW_SOURCE : DELIVERABLE,
                    v.getVersionNumber(),
                    s == null ? 1 : ((Number) s[1]).intValue(),
                    v.getSizeBytes() == null ? 0 : v.getSizeBytes(),
                    s == null ? (v.getSizeBytes() == null ? 0 : v.getSizeBytes()) : ((Number) s[3]).longValue(),
                    a.getFolderId(),
                    a.getClientId(),
                    a.getClientId() == null ? null : clientNames.get(a.getClientId()),
                    a.getTaskId(),
                    a.getTaskId() == null ? null : taskTitles.get(a.getTaskId()),
                    v.getCreatedAt());
        }).toList();
        return new StorageFileSearchResponse(files, truncated);
    }

    private static Integer parseClientId(String raw) {
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
