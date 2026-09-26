package xyz.hustlytasker.crm.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * V57 — files a brand under a folder, or takes it out of one. {@code brandFolderId} is deliberately nullable:
 * null (or an omitted field) puts the brand back at the tree's top level, which is a real choice, not a missing value.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetBrandFolderRequest {

    private String brandFolderId;
}
