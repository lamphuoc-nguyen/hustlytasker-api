package xyz.hustlytasker.billing.service;

import java.util.Collection;

/**
 * Port do {@code review} implement: tổng {@code ReviewVersion.sizeBytes} của file CÒN SỐNG ({@code deletedAt IS NULL}
 * — "file khách còn thấy; thùng rác mình chịu", legacy D5) trong các workspace đã cho. Byte thập phân, khớp R2.
 */
public interface StorageUsagePort {

    long liveBytes(Collection<String> workspaceIds);
}
