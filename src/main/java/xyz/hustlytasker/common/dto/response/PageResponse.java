package xyz.hustlytasker.common.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Page;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PageResponse<T> {
    private List<T> items;         // Danh sách dữ liệu thực tế
    private int currentPage;       // Trang hiện tại
    private int pageSize;          // Kích thước trang (số item / trang)
    private long totalElements;    // Tổng số lượng item trong DB
    private int totalPages;        // Tổng số trang
    private boolean hasNext;       // Có trang tiếp theo không?
    private boolean hasPrevious;   // Có trang trước đó không?

    /**
     * Hàm tiện ích giúp chuyển đổi trực tiếp từ đối tượng Page của Spring JPA
     * sang PageResponse của dự án chúng ta.
     */
    public static <T> PageResponse<T> of(Page<T> pageData) {
        return PageResponse.<T>builder()
                .items(pageData.getContent())
                .currentPage(pageData.getNumber() + 1) // Spring JPA đánh số trang từ 0, ta cộng 1 để Frontend dễ hiểu (trang 1, 2, 3...)
                .pageSize(pageData.getSize())
                .totalElements(pageData.getTotalElements())
                .totalPages(pageData.getTotalPages())
                .hasNext(pageData.hasNext())
                .hasPrevious(pageData.hasPrevious())
                .build();
    }
}