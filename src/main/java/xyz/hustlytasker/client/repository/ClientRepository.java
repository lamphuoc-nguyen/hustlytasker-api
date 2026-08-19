package xyz.hustlytasker.client.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.client.entity.Client;

import java.util.Optional;

// A5 stopgap — module chỉ đọc, không có method insert/update/delete nào ngoài những gì
// JpaRepository kế thừa sẵn (cố tình không dùng save()/delete() ở bất kỳ đâu trong task module).
@Repository
public interface ClientRepository extends JpaRepository<Client, Integer> {

    // B1 (message #6): validate clientId thuộc đúng profile trước khi gán vào Task.
    Optional<Client> findByIdAndProfileId(Integer id, String profileId);
}
