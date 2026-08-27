package xyz.hustlytasker.review.entity;

// Enum native Postgres "ReviewPipelineStatus" (V1__baseline.sql:188). 5 giá trị khớp đúng 5 state của
// diagram F06 — xem F06_REVIEW_UPLOAD_CHECKLIST.md §2 (11 transition).
//
//   UPLOADING  browser đang PUT part lên R2 qua presigned URL (byte KHÔNG đi qua server)
//   UPLOADED   completeUpload đã claim atomic, R2 finalize xong
//   PROCESSING Mux đang encode, muxAssetId được lưu bởi listener
//   READY      muxPlaybackId set, thành currentVersion của asset
//   FAILED     terminal — retry nghĩa là TẠO VERSION MỚI, không hồi sinh version cũ
public enum ReviewPipelineStatus {
    UPLOADING,
    UPLOADED,
    PROCESSING,
    READY,
    FAILED
}
