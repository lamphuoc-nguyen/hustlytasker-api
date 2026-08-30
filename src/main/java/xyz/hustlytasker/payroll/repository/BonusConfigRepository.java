package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.payroll.entity.BonusConfig;

import java.util.Optional;

@Repository
public interface BonusConfigRepository extends JpaRepository<BonusConfig, String> {

    // D9: profileId, KHÔNG workspaceId — bảng profile-scoped duy nhất của F13. Đo trên Neon 2026-08-30:
    // đúng 1 dòng tồn tại, nên Optional.empty() là ca THƯỜNG, không phải hiếm — caller (msg#20) phải xử
    // lý nhánh rỗng như trạng thái bình thường, không phải lỗi bất ngờ.
    Optional<BonusConfig> findByProfileId(String profileId);
}
