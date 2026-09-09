package xyz.hustlytasker.common.repository;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// F17 D13 (2026-09-09): escape hatch có chủ đích cho trục profile của WorkspaceScopedRepositoryTest —
// cùng vai trò với CrossWorkspaceQuery ở trục workspace. Một query trên entity implements
// ProfileScopedEntity CỐ Ý không lọc theo profileId (vd. sweep đối soát toàn hệ thống với Paddle, tra
// cứu theo id subscription của cổng, đếm thành viên của một pool) phải ghi lý do ở đây; thiếu annotation
// thì method bị coi là lỗ hổng thật và build đỏ.
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface CrossProfileQuery {

    String value();
}
