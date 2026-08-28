// F09 E3 — xem lý do ở `review/entity/package-info.java`. `portal` chỉ gọi các method ĐỌC mới thêm
// (`ReviewAssetRepository.findByWorkspaceIdInAndClientIdInAndDeletedAtIsNull`,
// `ReviewVersionRepository.findByWorkspaceIdInAndAssetIdInAndPipelineStatusAndDeletedAtIsNull`) — các
// method GHI (CAS pipelineStatus, reviewState, ...) vẫn chỉ được gọi từ bên trong `review`.
@org.springframework.modulith.NamedInterface("repository")
package xyz.hustlytasker.review.repository;
