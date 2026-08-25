package xyz.hustlytasker.common.entity;

// Ưu tiên 2 (audit F05 2026-08-19): Node.js legacy dùng getWorkspacePrisma(workspaceId) — một
// Prisma client ĐÃ SCOPE SẴN mọi query theo workspace, nên quên lọc là không thể xảy ra. Spring
// không có tương đương tự động; entity nào implement interface này khai báo nó thuộc về đúng MỘT
// Workspace, để WorkspaceScopedRepositoryTest (reflection, chạy trong mvn test — không phải Hibernate
// Filter, xem lý do ở comment đầu file test đó) buộc MỌI repository query trả về nhiều dòng của nó
// phải lọc workspaceId hoặc khai báo rõ lý do bằng @CrossWorkspaceQuery.
public interface WorkspaceScopedEntity {

    String getWorkspaceId();
}
