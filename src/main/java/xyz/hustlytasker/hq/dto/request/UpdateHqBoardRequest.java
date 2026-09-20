package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Edit an HQ board. A field left out stays as it is; {@code description: null} clears it and {@code folderId: null}
 * takes the board out of its folder — hence the "provided" flags (same merge as the profile settings PATCH).
 */
@Getter
@NoArgsConstructor
public class UpdateHqBoardRequest {

    @Size(max = 120, message = "Tên board tối đa 120 ký tự")
    private String name;

    @Size(max = 300, message = "Mô tả tối đa 300 ký tự")
    private String description;

    private String folderId;

    private boolean nameProvided;
    private boolean descriptionProvided;
    private boolean folderIdProvided;

    public void setName(String name) {
        this.name = name;
        this.nameProvided = true;
    }

    public void setDescription(String description) {
        this.description = description;
        this.descriptionProvided = true;
    }

    public void setFolderId(String folderId) {
        this.folderId = folderId;
        this.folderIdProvided = true;
    }
}
