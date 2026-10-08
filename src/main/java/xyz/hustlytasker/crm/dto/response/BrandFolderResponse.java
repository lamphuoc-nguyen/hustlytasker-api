package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.client.entity.BrandFolder;

/** V57 — one sidebar heading: what it is called and where it sits. The brands in it carry its id. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BrandFolderResponse {

    private String id;
    private String name;
    private Integer position;

    public static BrandFolderResponse fromEntity(BrandFolder folder) {
        return BrandFolderResponse.builder()
                .id(folder.getId())
                .name(folder.getName())
                .position(folder.getPosition())
                .build();
    }
}
