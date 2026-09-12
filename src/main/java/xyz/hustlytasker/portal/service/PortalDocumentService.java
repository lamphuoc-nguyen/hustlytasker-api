package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.response.PortalDocumentLink;
import xyz.hustlytasker.portal.dto.response.PortalDocumentResponse;

import java.io.OutputStream;
import java.util.List;
import java.util.Set;

/**
 * F09 E3 — {@code ShareDocumentActions}/{@code DownloadZipRoute}, cụm KHÔNG có sequence coverage (§3
 * "what the sequence does not cover"). Cả ba method dưới đây đều gác bởi
 * {@code ShareLinkScope.allowDownload()}: đây là MỘT cụm tính năng ("tải tài liệu"), không phải ba
 * tính năng độc lập — hiện một danh sách tài liệu mà khách không được tải chẳng có giá trị gì, nên
 * list/link/zip đều đóng cùng nhau khi cờ này false, cùng khuôn {@code canApprove} đóng cả approve lẫn
 * request-changes.
 *
 * <p>"Tài liệu" ở đây LÀ {@code ReviewVersion} — dự án chỉ có video (F06 scope decision), không có upload
 * loại khác. Chỉ version {@code pipelineStatus=READY} mới xuất hiện; {@code showAllVersions=false} thì
 * mỗi asset chỉ hiện đúng bản hiện hành ({@code ReviewAsset.currentVersionId}).
 *
 * <p><b>Phạm vi = Task khách đã yêu cầu.</b> Chỉ asset của Task sinh ra từ {@code ClientTaskRequest} ACCEPTED trong
 * phạm vi link, và Task đó vẫn còn thuộc client/workspace của link. Cả ba method dùng chung một phép lọc, nên id của file
 * ngoài danh sách cũng không lấy được link hay zip.
 */
public interface PortalDocumentService {

    /** {@code getDocumentsViaToken}. */
    List<PortalDocumentResponse> listDocuments(ShareLinkScope scope);

    /**
     * {@code downloadDocumentsViaToken(token, versionIds)} — trả presigned URL cho các version ĐÃ CHỌN, kèm
     * {@code Content-Disposition: attachment} theo tên file (mở URL là tải, không phát video ngay trong tab).
     * Id ngoài phạm vi/không READY âm thầm vắng mặt khỏi kết quả (không phải lỗi) — đây là một batch
     * lookup nhiều id, không phải một tài nguyên đơn; từ chối cả yêu cầu vì một id lạ sẽ khiến ai đó dò
     * được id nào tồn tại bằng cách thử từng cái.
     */
    List<PortalDocumentLink> presignDownloadLinks(ShareLinkScope scope, Set<String> versionIds);

    /**
     * {@code DownloadZipRoute}. {@code assetIds}, KHÔNG PHẢI {@code versionIds} — zip luôn lấy bản HIỆN
     * HÀNH của mỗi asset, bất kể {@code showAllVersions}; "tải mọi phiên bản cũ dưới dạng zip" không có
     * ca sử dụng nào trong diagram nên không bịa thêm.
     *
     * <p>Validate TRƯỚC khi trả về entry để controller có thể ném lỗi thành JSON sạch — một khi đã bắt
     * đầu ghi byte zip vào response thì không còn cách nào lùi lại thành một lỗi HTTP có cấu trúc nữa.
     */
    List<DocumentZipEntry> resolveZipEntries(ShareLinkScope scope, Set<String> assetIds);

    /** Streaming thật — KHÔNG validate gì thêm ở đây, {@link #resolveZipEntries} đã làm xong việc đó. */
    void writeZip(List<DocumentZipEntry> entries, OutputStream out);

    /** Tên khác {@code java.util.zip.ZipEntry} có chủ đích — tránh đụng tên với chính lớp JDK dùng để ghi zip. */
    record DocumentZipEntry(String fileName, String r2Key) {
    }
}
