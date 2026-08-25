package xyz.hustlytasker.common.repository;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// Ưu tiên 2: escape hatch có chủ đích cho WorkspaceScopedRepositoryTest. Một số query trên entity
// implements WorkspaceScopedEntity CỐ Ý không lọc theo workspaceId — vd. cron quét toàn hệ thống,
// hoặc query scoped theo một trục tenancy khác (userId, profileId). Đánh dấu tường minh ở đây thay
// vì để test tự nới lỏng ngầm — thiếu annotation này thì method bị coi là lỗ hổng thật và build đỏ.
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface CrossWorkspaceQuery {

    String value();
}
