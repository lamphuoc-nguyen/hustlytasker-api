package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;

/** msg#8–13 — dựng nội dung trang portal từ một {@link ShareLinkScope} đã resolve. */
public interface PortalSnapshotService {

    PortalSnapshotResponse build(ShareLinkScope scope);
}
