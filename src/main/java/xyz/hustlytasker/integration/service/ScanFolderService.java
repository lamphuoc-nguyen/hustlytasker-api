package xyz.hustlytasker.integration.service;

import xyz.hustlytasker.integration.dto.request.ScanFolderRequest;
import xyz.hustlytasker.integration.dto.response.ScanFolderResponse;

public interface ScanFolderService {

    /**
     * Quét một link thư mục đám mây rồi đổ các file tìm được thành một lô task.
     *
     * <p>Trả về {@link ScanFolderResponse} chứ không {@code void}: xem javadoc của record đó — kiểu
     * trả {@code void} khiến "quét xong tạo 12 task" và "chẳng có gì chạy cả" trông giống hệt nhau
     * từ phía client, và trạng thái thứ hai là trạng thái thật của bản cũ ở mọi lượt gọi.
     */
    ScanFolderResponse scanFolder(String workspaceId, String userId, ScanFolderRequest request);
}
