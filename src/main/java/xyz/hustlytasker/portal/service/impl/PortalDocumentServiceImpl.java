package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.dto.response.PortalDocumentLink;
import xyz.hustlytasker.portal.dto.response.PortalDocumentResponse;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.portal.service.PortalDocumentService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.portal.ClientDownloadAccess;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.task.repository.TaskRepository;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.ZipOutputStream;

/**
 * F09 E3. Xem javadoc {@link PortalDocumentService}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalDocumentServiceImpl implements PortalDocumentService {

    /** Đủ dài cho một lượt tải thật, chật với script gom link hàng loạt rồi phát tán sau. */
    private static final Duration DOWNLOAD_LINK_TTL = Duration.ofMinutes(15);

    /** Chặn kỹ thuật cơ bản — không phải chính sách sản phẩm — cho một batch id trong MỘT request. */
    private static final int MAX_IDS_PER_REQUEST = 100;

    private final ReviewAssetRepository reviewAssetRepository;
    private final ReviewVersionRepository reviewVersionRepository;
    private final ClientTaskRequestRepository clientTaskRequestRepository;
    private final TaskRepository taskRepository;
    private final ClientDownloadAccess clientDownloadAccess;
    private final R2Storage r2Storage;

    @Override
    @Transactional(readOnly = true)
    public List<PortalDocumentResponse> listDocuments(ShareLinkScope scope) {
        Map<String, ReviewAsset> assetsById = loadScopedAssetsById(scope);
        if (assetsById.isEmpty()) {
            return List.of();
        }
        List<ReviewVersion> readyVersions = readyVersionsFor(scope, assetsById.keySet());
        Set<String> downloadable = downloadableVersionIds(readyVersions, assetsById);

        return readyVersions.stream()
                .filter(v -> downloadable.contains(v.getId()))
                .filter(v -> scope.showAllVersions()
                        || v.getId().equals(assetsById.get(v.getAssetId()).getCurrentVersionId()))
                .map(v -> toResponse(v, assetsById.get(v.getAssetId())))
                .sorted((a, b) -> b.uploadedAt() == null ? -1
                        : a.uploadedAt() == null ? 1 : b.uploadedAt().compareTo(a.uploadedAt()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PortalDocumentLink> presignDownloadLinks(ShareLinkScope scope, Set<String> versionIds) {
        if (versionIds == null || versionIds.isEmpty()) {
            return List.of();
        }
        if (versionIds.size() > MAX_IDS_PER_REQUEST) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        Map<String, ReviewAsset> assetsById = loadScopedAssetsById(scope);
        if (assetsById.isEmpty()) {
            return List.of();
        }
        List<ReviewVersion> readyVersions = readyVersionsFor(scope, assetsById.keySet());

        Set<String> downloadable = downloadableVersionIds(readyVersions, assetsById);

        // Id ngoài phạm vi âm thầm vắng mặt — xem javadoc interface về lý do không ném lỗi cho một batch. VX-R02: một
        // bản khách chưa được phép tải cũng vắng mặt y hệt, không phải lỗi riêng.
        return readyVersions.stream()
                .filter(v -> versionIds.contains(v.getId()) && downloadable.contains(v.getId()) && v.getR2Key() != null)
                .map(v -> PortalDocumentLink.builder()
                        .versionId(v.getId())
                        // attachment theo tên file: trình duyệt lưu file thay vì mở video ngay trong tab.
                        // AF C1 (3): nhánh không tên file là presign inline ⇒ ép kiểu phục vụ (xem ReviewMediaTypes).
                        .url(v.getFileName() == null
                                ? r2Storage.presignViewObject(v.getR2Key(), DOWNLOAD_LINK_TTL,
                                        xyz.hustlytasker.review.storage.ReviewMediaTypes.servedContentType(v.getMimeType()))
                                : r2Storage.presignGetObject(v.getR2Key(), DOWNLOAD_LINK_TTL, v.getFileName()))
                        .build())
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentZipEntry> resolveZipEntries(ShareLinkScope scope, Set<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            throw new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
        }
        if (assetIds.size() > MAX_IDS_PER_REQUEST) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        Map<String, ReviewAsset> assetsById = loadScopedAssetsById(scope);
        List<ReviewVersion> readyVersions = readyVersionsFor(scope, assetsById.keySet());

        Set<String> downloadable = downloadableVersionIds(readyVersions, assetsById);

        // Zip luôn lấy BẢN HIỆN HÀNH của mỗi asset yêu cầu, bất kể showAllVersions — xem javadoc interface.
        Set<String> usedNames = new HashSet<>();
        List<DocumentZipEntry> entries = readyVersions.stream()
                .filter(v -> assetIds.contains(v.getAssetId()) && downloadable.contains(v.getId()))
                .filter(v -> v.getId().equals(assetsById.get(v.getAssetId()).getCurrentVersionId()))
                .map(v -> new DocumentZipEntry(uniqueFileName(usedNames, v.getFileName()), v.getR2Key()))
                .filter(e -> e.r2Key() != null)
                .toList();

        if (entries.isEmpty()) {
            // Mọi id đều ngoài phạm vi, hoặc chưa có bản nào READY — cùng một lỗi uniform với mọi
            // "không có gì ở đây" khác của module này.
            throw new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
        }
        return entries;
    }

    @Override
    public void writeZip(List<DocumentZipEntry> entries, OutputStream out) {
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            // "archiver store mode" của diagram — video đã nén sẵn (Mux/H.264), nén lại tốn CPU cho một
            // VPS 2GB mà không đổi được gì đáng kể. Deflater.NO_COMPRESSION thay vì ZipEntry.STORED
            // thật: STORED bắt buộc biết trước CRC32 + kích thước chưa nén, tức phải đọc trọn object
            // trước khi ghi entry đầu tiên — đúng thứ streaming muốn tránh. Mức nén 0 vẫn không nén,
            // nhưng không cần biết gì trước khi bắt đầu ghi.
            zos.setLevel(Deflater.NO_COMPRESSION);
            for (DocumentZipEntry entry : entries) {
                zos.putNextEntry(new java.util.zip.ZipEntry(entry.fileName()));
                try (InputStream in = r2Storage.openObjectStream(entry.r2Key())) {
                    in.transferTo(zos);
                } finally {
                    zos.closeEntry();
                }
            }
        } catch (IOException e) {
            log.error("F09 E3: dựng zip thất bại, {} tài liệu", entries.size(), e);
            throw new AppException(ErrorCode.PORTAL_DOCUMENT_ZIP_FAILED);
        }
    }

    // ================================================================================ Chung

    /**
     * VX-R02 — which of these versions the client may take, under the agency's download policy (ALWAYS / after they
     * approved it / only tasks the team opened). {@code review} owns the rule; assets can span workspaces, so it is
     * asked once per workspace.
     *
     * <p>This replaced the old {@code ClientShareLink.allowDownload} gate: that column has never had a writer, so the
     * Files tab answered "not available" for every client of every agency.
     */
    private Set<String> downloadableVersionIds(List<ReviewVersion> versions, Map<String, ReviewAsset> assetsById) {
        Map<String, Map<String, String>> byWorkspace = new HashMap<>();
        for (ReviewVersion version : versions) {
            ReviewAsset asset = assetsById.get(version.getAssetId());
            if (asset != null) {
                byWorkspace.computeIfAbsent(asset.getWorkspaceId(), k -> new HashMap<>())
                        .put(version.getId(), asset.getTaskId());
            }
        }
        Set<String> allowed = new HashSet<>();
        byWorkspace.forEach((workspaceId, candidates) ->
                allowed.addAll(clientDownloadAccess.downloadableVersions(workspaceId, candidates)));
        return allowed;
    }

    /**
     * Asset SỐNG của các Task khách đã yêu cầu: {@code ClientTaskRequest} ACCEPTED trong phạm vi link ⇒ {@code taskId}
     * ⇒ lọc lại Task còn thuộc client/workspace của link ⇒ {@code ReviewAsset.taskId}.
     *
     * <p>Bước lọc lại Task không thừa: staff đổi client của Task sau khi duyệt thì yêu cầu vẫn nằm trong phạm vi cũ, nhưng
     * file giờ là của client mới. Không lọc theo {@code ReviewAsset.clientId} — không đường upload nào ghi cột đó.
     */
    private Map<String, ReviewAsset> loadScopedAssetsById(ShareLinkScope scope) {
        if (scope.workspaceIds().isEmpty() || scope.clientIds().isEmpty()) {
            return Map.of();
        }
        List<String> requestedTaskIds = clientTaskRequestRepository.findRequestedTaskIds(
                scope.profileId(), scope.workspaceIds(), scope.clientIds(), ClientRequestStatus.ACCEPTED);
        if (requestedTaskIds.isEmpty()) {
            return Map.of();
        }
        List<String> taskIds = taskRepository.findPortalTaskIdsByIdIn(
                requestedTaskIds, scope.workspaceIds(), scope.clientIds());
        if (taskIds.isEmpty()) {
            return Map.of();
        }
        return reviewAssetRepository
                .findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(scope.workspaceIds(), taskIds)
                .stream()
                .collect(Collectors.toMap(ReviewAsset::getId, a -> a));
    }

    private List<ReviewVersion> readyVersionsFor(ShareLinkScope scope, Set<String> assetIds) {
        if (assetIds.isEmpty()) {
            return List.of();
        }
        return reviewVersionRepository.findByWorkspaceIdInAndAssetIdInAndPipelineStatusAndDeletedAtIsNull(
                scope.workspaceIds(), assetIds, ReviewPipelineStatus.READY);
    }

    private PortalDocumentResponse toResponse(ReviewVersion v, ReviewAsset asset) {
        boolean current = v.getId().equals(asset.getCurrentVersionId());
        ReviewMediaKind mediaKind = v.getMediaKind() != null ? v.getMediaKind() : asset.getMediaKind();
        // Ảnh: xem trước bằng chính bản gốc — allowDownload đã mở nên khách vốn tải được file này. Video không có poster ở
        // đây: thumbnail Mux cần vé ký của `review.media`, NamedInterface đó chưa mở cho `portal`.
        String previewUrl = current && mediaKind == ReviewMediaKind.IMAGE && v.getR2Key() != null
                // AF C1 (3): xem trước inline ⇒ ép kiểu phục vụ, không tin kiểu R2 lưu từ PUT của client.
                ? r2Storage.presignViewObject(v.getR2Key(), DOWNLOAD_LINK_TTL,
                        xyz.hustlytasker.review.storage.ReviewMediaTypes.servedContentType(v.getMimeType()))
                : null;
        return PortalDocumentResponse.builder()
                .versionId(v.getId())
                .assetId(v.getAssetId())
                .taskId(asset.getTaskId())
                .fileName(v.getFileName())
                .versionNumber(v.getVersionNumber())
                .currentVersion(current)
                .mediaKind(mediaKind)
                .sizeBytes(v.getSizeBytes())
                .mimeType(v.getMimeType())
                .uploadedAt(v.getUploadedAt())
                .previewUrl(previewUrl)
                .build();
    }

    /** Hai asset trùng tên gốc sẽ đè entry trong zip nếu không khử trùng — hậu tố {@code (2)}, {@code (3)}... */
    private static String uniqueFileName(Set<String> usedNames, String fileName) {
        String candidate = fileName == null ? "file" : fileName;
        int suffix = 2;
        while (!usedNames.add(candidate)) {
            candidate = insertSuffix(fileName == null ? "file" : fileName, suffix++);
        }
        return candidate;
    }

    private static String insertSuffix(String fileName, int suffix) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0
                ? fileName.substring(0, dot) + " (" + suffix + ")" + fileName.substring(dot)
                : fileName + " (" + suffix + ")";
    }
}
