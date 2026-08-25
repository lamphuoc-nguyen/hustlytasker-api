package xyz.hustlytasker;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Ưu tiên 2 (audit F05 2026-08-19): thay cho {@code getWorkspacePrisma()} — Prisma client Node.js
 * legacy tự động scope MỌI query theo workspace, nên "quên WHERE workspaceId" không thể xảy ra.
 * Spring Data không có tương đương tự động, và Hibernate {@code @FilterDef}/{@code @Filter} bị loại
 * (xem báo cáo Ưu tiên 2): filter đó đòi biết workspaceId TRƯỚC khi query chạy, nhưng pattern
 * IDOR-generic-404 đã tested khắp F02-F04 ({@code loadTaskForCaller}, G3) làm ngược lại — fetch
 * bằng ID trước, workspaceId đọc RA TỪ chính row đó rồi mới verify — filter sẽ hoặc không kịp bật
 * (vô dụng) hoặc chặn luôn truy vấn ban đầu (vỡ 404-generic). AOP tầng service cũng không chạm được
 * gốc vấn đề: nó thấy method có tham số {@code workspaceId} chứ không thấy CÂU QUERY có lọc theo
 * nó hay không.
 *
 * <p>Cơ chế ở đây: mọi entity implement {@link WorkspaceScopedEntity} + mọi repository method của
 * nó trả về NHIỀU dòng (List/Page/Slice/Stream) hoặc là {@code @Modifying} không tự giới hạn 1 dòng
 * theo khoá chính, bị quét bằng reflection và buộc phải: (a) tên method / nội dung {@code @Query}
 * chứa {@code workspaceId}, hoặc (b) đánh dấu tường minh {@link CrossWorkspaceQuery} kèm lý do. Build
 * đỏ nếu thiếu cả hai — đây là dạng "base repository pattern" nhưng enforce bằng test thay vì bằng
 * class cha bắt buộc kế thừa, để không phải đổi {@code repositoryBaseClass} toàn cục (ảnh hưởng cả
 * 12 repository KHÔNG liên quan workspace).
 *
 * <p><b>Cố ý KHÔNG kiểm</b> single-entity lookup ({@code Optional<T>}/{@code T}, gồm cả
 * {@code findById} kế thừa) — đó là bề mặt rủi ro khác (rò 1 row đã biết ID) và codebase này đã có
 * pattern riêng, tested (probe pattern IDOR + {@code loadTaskForCaller}), không cần cơ chế này.
 */
class WorkspaceScopedRepositoryTest {

    // @Modifying có @Query dạng "WHERE t.id = :id [AND ...]" — CAS 1 dòng theo khoá chính, id đã
    // được validate bởi caller (loadTaskForCaller/tương đương) TRƯỚC khi gọi, nên không cần lọc
    // workspaceId lần nữa ở đây — thêm vào sẽ vô nghĩa vì id không bao giờ trùng giữa 2 workspace.
    private static final Pattern ID_SCOPED_MODIFYING = Pattern.compile("\\.id\\s*=\\s*:", Pattern.CASE_INSENSITIVE);

    @Test
    void everyMultiRowQueryOnAWorkspaceScopedEntityFiltersByWorkspaceIdOrIsJustified() throws ClassNotFoundException {
        List<String> violations = new ArrayList<>();

        // isCandidateComponent mặc định loại BỎ interface (chỉ nhận concrete class) — mọi repository
        // Spring Data ở đây đều là interface, nên phải override để nó không âm thầm quét-rỗng-rồi-xanh.
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
        scanner.addIncludeFilter(new AnnotationTypeFilter(Repository.class));

        for (var candidate : scanner.findCandidateComponents("xyz.hustlytasker")) {
            Class<?> repositoryInterface = Class.forName(candidate.getBeanClassName());
            if (!JpaRepository.class.isAssignableFrom(repositoryInterface)) {
                continue;
            }

            Class<?> entityType = resolveEntityType(repositoryInterface);
            if (entityType == null || !WorkspaceScopedEntity.class.isAssignableFrom(entityType)) {
                continue;
            }

            for (Method method : repositoryInterface.getDeclaredMethods()) {
                if (method.isAnnotationPresent(CrossWorkspaceQuery.class)) {
                    continue;
                }

                Query queryAnnotation = method.getAnnotation(Query.class);
                String queryText = queryAnnotation != null ? queryAnnotation.value() : "";
                boolean isModifying = method.isAnnotationPresent(Modifying.class);
                boolean returnsMultipleRows = Iterable.class.isAssignableFrom(method.getReturnType())
                        || Stream.class.isAssignableFrom(method.getReturnType());
                boolean isIdScopedSingleRowWrite = isModifying && ID_SCOPED_MODIFYING.matcher(queryText).find();

                boolean mustBeScoped = returnsMultipleRows || (isModifying && !isIdScopedSingleRowWrite);
                if (!mustBeScoped) {
                    continue;
                }

                boolean scopedByName = method.getName().toLowerCase().contains("workspaceid");
                boolean scopedByQuery = queryText.toLowerCase().contains("workspaceid");
                if (!scopedByName && !scopedByQuery) {
                    violations.add(repositoryInterface.getSimpleName() + "." + method.getName()
                            + "() — trả về nhiều dòng của " + entityType.getSimpleName()
                            + " mà không lọc workspaceId, và không có @CrossWorkspaceQuery giải thích lý do");
                }
            }
        }

        if (!violations.isEmpty()) {
            fail("Query có thể rò dữ liệu xuyên workspace (thêm điều kiện workspaceId, hoặc đánh dấu "
                    + "@CrossWorkspaceQuery(\"lý do\") nếu cố ý):\n  - "
                    + String.join("\n  - ", violations));
        }
    }

    private static Class<?> resolveEntityType(Class<?> repositoryInterface) {
        for (Type type : repositoryInterface.getGenericInterfaces()) {
            if (type instanceof ParameterizedType parameterized) {
                if (parameterized.getRawType() == JpaRepository.class) {
                    return (Class<?>) parameterized.getActualTypeArguments()[0];
                }
                if (parameterized.getRawType() instanceof Class<?> rawClass
                        && JpaRepository.class.isAssignableFrom(rawClass)) {
                    Class<?> resolved = resolveEntityType(rawClass);
                    if (resolved != null) {
                        return resolved;
                    }
                }
            } else if (type instanceof Class<?> rawInterface && JpaRepository.class.isAssignableFrom(rawInterface)) {
                Class<?> resolved = resolveEntityType(rawInterface);
                if (resolved != null) {
                    return resolved;
                }
            }
        }
        return null;
    }
}
