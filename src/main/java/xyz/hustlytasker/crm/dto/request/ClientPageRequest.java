package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.crm.entity.ClientPageKind;
import xyz.hustlytasker.crm.entity.ClientPageSection;

import java.util.List;

/**
 * Create or replace one project page. {@code kind} is fixed once the page exists (an update ignores it). A DOCUMENT
 * carries {@code content} (its HTML); a LINKS page carries {@code links}. Each link's URL shape is checked in the
 * service, where the error can say which one.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientPageRequest {

    /** Required on create; ignored on update. */
    private ClientPageKind kind;

    /** Defaults to MANAGEMENT. */
    private ClientPageSection section;

    @NotBlank(message = "title không được để trống")
    @Size(max = 120, message = "title tối đa 120 ký tự")
    private String title;

    /** A DOCUMENT's HTML — the same ceiling as a project brief. */
    @Size(max = 50_000, message = "content tối đa 50000 ký tự")
    private String content;

    /** A LINKS page's entries, in order. */
    @Size(max = 50, message = "tối đa 50 link mỗi trang")
    private List<Link> links;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Link {
        @NotBlank(message = "label không được để trống")
        @Size(max = 120, message = "label tối đa 120 ký tự")
        private String label;

        @NotBlank(message = "url không được để trống")
        @Size(max = 2048, message = "url tối đa 2048 ký tự")
        private String url;
    }
}
