package xyz.hustlytasker.mcp.server;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Đọc tham số tool + dựng JSON Schema + phân trang có trần (D-BG7-7). SDK đã kiểm tham số theo schema trước khi gọi tool
 * ({@code validateToolInputs(true)}); các hàm đọc ở đây vẫn chịu được kiểu số khác nhau (Integer/Long/Double) và giá trị thiếu.
 */
public final class McpArgs {

    /** Trần cỡ trang của mọi tool (Spring mặc định 2000 — D-BG7-7). */
    public static final int MAX_PAGE_SIZE = 50;
    public static final int DEFAULT_PAGE_SIZE = 20;
    /** Cột task được phép sort — mọi giá trị khác bị schema chặn, và {@link #taskPage} bỏ qua nếu lọt tới. */
    public static final List<String> TASK_SORTS = List.of("createdAt", "updatedAt", "deadline", "title");

    private McpArgs() {
    }

    // ---- đọc tham số -------------------------------------------------------------------------------------------

    public static String string(Map<String, Object> args, String name) {
        Object value = args.get(name);
        if (value == null) {
            return null;
        }
        String s = value.toString().trim();
        return s.isEmpty() ? null : s;
    }

    public static Integer integer(Map<String, Object> args, String name) {
        return args.get(name) instanceof Number n ? n.intValue() : null;
    }

    public static List<String> strings(Map<String, Object> args, String name) {
        if (!(args.get(name) instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(v -> v != null && !v.toString().isBlank()).map(v -> v.toString().trim()).toList();
    }

    // ---- phân trang ---------------------------------------------------------------------------------------------

    /** {@code page} ≥ 0, {@code size} 1..{@value #MAX_PAGE_SIZE}; sort theo {@link #TASK_SORTS}, mặc định {@code createdAt desc}. */
    public static PageRequest taskPage(Map<String, Object> args) {
        String sort = string(args, "sort");
        if (sort == null || !TASK_SORTS.contains(sort)) {
            sort = "createdAt";
        }
        Sort.Direction direction = "asc".equalsIgnoreCase(string(args, "direction")) ? Sort.Direction.ASC : Sort.Direction.DESC;
        return PageRequest.of(pageNumber(args), pageSize(args), Sort.by(direction, sort));
    }

    public static int pageNumber(Map<String, Object> args) {
        Integer page = integer(args, "page");
        return page == null || page < 0 ? 0 : page;
    }

    public static int pageSize(Map<String, Object> args) {
        Integer size = integer(args, "size");
        if (size == null || size < 1) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    public static McpPage page(Page<?> page) {
        return new McpPage(List.copyOf(page.getContent()), page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages(), page.hasNext());
    }

    public record McpPage(List<?> items, int page, int size, long totalElements, int totalPages, boolean hasNext) {
    }

    // ---- JSON Schema ------------------------------------------------------------------------------------------

    public static Map<String, Object> object(Map<String, Object> properties, String... required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (required.length > 0) {
            schema.put("required", List.of(required));
        }
        schema.put("additionalProperties", false);
        return schema;
    }

    public static Map<String, Object> props(Object... nameThenSchema) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (int i = 0; i < nameThenSchema.length; i += 2) {
            props.put((String) nameThenSchema[i], nameThenSchema[i + 1]);
        }
        return props;
    }

    public static Map<String, Object> str(String description) {
        return Map.of("type", "string", "description", description);
    }

    public static Map<String, Object> str(String description, int minLength, int maxLength) {
        return Map.of("type", "string", "description", description, "minLength", minLength, "maxLength", maxLength);
    }

    public static Map<String, Object> id(String description) {
        return str(description, 1, 64);
    }

    public static Map<String, Object> date(String description) {
        return Map.of("type", "string", "format", "date", "description", description);
    }

    public static Map<String, Object> enumOf(String description, java.util.Collection<String> values) {
        return Map.of("type", "string", "description", description, "enum", List.copyOf(values));
    }

    public static Map<String, Object> enumArray(String description, Set<String> values) {
        return Map.of("type", "array", "description", description, "uniqueItems", true,
                "items", Map.of("type", "string", "enum", List.copyOf(values)));
    }

    public static Map<String, Object> integer(String description, int minimum, int maximum) {
        return Map.of("type", "integer", "description", description, "minimum", minimum, "maximum", maximum);
    }

    /** {@code page} + {@code size} dùng chung cho mọi tool có phân trang. */
    public static Object[] pagingProps() {
        return new Object[]{
                "page", integer("Zero-based page number (default 0).", 0, 100_000),
                "size", integer("Page size, 1-" + MAX_PAGE_SIZE + " (default " + DEFAULT_PAGE_SIZE + ").", 1, MAX_PAGE_SIZE)
        };
    }

    /** {@link #pagingProps} + {@code sort}/{@code direction} cho danh sách task. */
    public static Object[] taskPagingProps() {
        Object[] paging = pagingProps();
        Object[] all = java.util.Arrays.copyOf(paging, paging.length + 4);
        all[paging.length] = "sort";
        all[paging.length + 1] = enumOf("Sort field (default createdAt).", TASK_SORTS);
        all[paging.length + 2] = "direction";
        all[paging.length + 3] = enumOf("Sort direction (default desc).", List.of("asc", "desc"));
        return all;
    }

    public static Object[] concat(Object[] a, Object... b) {
        Object[] all = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, all, a.length, b.length);
        return all;
    }
}
