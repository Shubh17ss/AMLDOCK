package nz.amldock.user.vetting;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserVettingRepository extends JpaRepository<UserVetting, Long> {

    Optional<UserVetting> findByUserIdAndRealEstateFirmId(Long userId, Long realEstateFirmId);

    /** Locked, so the version a save was based on is compared against one nobody else is changing. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM UserVetting v WHERE v.userId = :userId AND v.realEstateFirmId = :firmId")
    Optional<UserVetting> findForUpdate(@Param("userId") Long userId, @Param("firmId") Long firmId);

    /** An empty record, unless there is one: two first writes at once both find the same row. */
    @Modifying
    @Query(value = """
            INSERT INTO user_vetting (app_user_id, real_estate_firm_id)
            VALUES (:userId, :firmId)
            ON CONFLICT ON CONSTRAINT uq_user_vetting_user_firm DO NOTHING
            """, nativeQuery = true)
    int createIfAbsent(@Param("userId") Long userId, @Param("firmId") Long firmId);
}
