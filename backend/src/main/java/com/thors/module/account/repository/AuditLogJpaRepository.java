package com.thors.module.account.repository;

import com.thors.module.account.entity.AuditLogEntity;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi / đọc nhật ký audit_log qua JPA (truy vấn sinh từ tên hàm).
 *
 * <p>Các hàm đọc trả {@link Entry} (chỉ lấy vài cột) thay vì entity: dòng vừa {@code save} trong cùng
 * transaction còn {@code performedAt = null} trong bộ nhớ đệm (DB mới điền giờ), đọc bằng entity sẽ nhận
 * lại đúng bản đó; đọc theo cột thì luôn lấy giá trị trong DB.
 */
@Transactional
public interface AuditLogJpaRepository extends JpaRepository<AuditLogEntity, Long> {

  /** Vài cột của một dòng nhật ký. */
  interface Entry {
    String getActionType();

    String getNewValue();

    LocalDateTime getPerformedAt();
  }

  /** Dòng mới nhất của một loại thao tác trên một đối tượng (vd lần gửi OTP gần nhất của user). */
  Optional<Entry> findFirstByEntityAffectedAndEntityIdAndActionTypeOrderByLogIdDesc(
      String entity, Long entityId, String action);

  /** 6 dòng mới nhất thuộc các loại thao tác đã cho (đếm số lần đăng nhập sai liên tiếp). */
  List<Entry> findTop6ByEntityAffectedAndEntityIdAndActionTypeInOrderByLogIdDesc(
      String entity, Long entityId, Collection<String> actions);

  /**
   * Đếm số dòng của một loại thao tác trên một đối tượng sau một thời điểm (vd số lần gửi OTP trong 1 giờ).
   */
  long countByEntityAffectedAndEntityIdAndActionTypeAndPerformedAtAfter(
      String entity, Long entityId, String action, LocalDateTime after);
}
