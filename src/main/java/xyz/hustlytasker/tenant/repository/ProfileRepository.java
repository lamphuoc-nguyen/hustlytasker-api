package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.Profile;

@Repository
public interface ProfileRepository extends JpaRepository<Profile, String> {
}
