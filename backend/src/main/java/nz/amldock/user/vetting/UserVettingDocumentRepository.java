package nz.amldock.user.vetting;

import nz.amldock.document.DocumentStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserVettingDocumentRepository extends JpaRepository<UserVettingDocument, Long> {

    List<UserVettingDocument> findAllByUserVettingIdAndDocumentStatusOrderByIdDesc(
            Long userVettingId, DocumentStatus documentStatus);

    Optional<UserVettingDocument> findByIdAndUserVettingId(Long id, Long userVettingId);
}
