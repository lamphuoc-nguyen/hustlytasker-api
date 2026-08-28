package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;

@Repository
public interface ClientTaskRequestRepository extends JpaRepository<ClientTaskRequest, String> {
}
