package com.thors.module.account.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicInsert;

/** Bảng {@code audit_log}: nhật ký thao tác. {@code performed_at} do DB điền (CURRENT_TIMESTAMP). */
@Entity
@Table(name = "audit_log")
@DynamicInsert
public class AuditLogEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "log_id")
  public Long logId;

  /** Người làm; null khi hệ thống tự ghi. */
  @Column(name = "user_id")
  public Integer userId;

  @Column(name = "action_type")
  public String actionType;

  @Column(name = "entity_affected")
  public String entityAffected;

  @Column(name = "entity_id")
  public Long entityId;

  @Column(name = "old_value")
  public String oldValue;

  @Column(name = "new_value")
  public String newValue;

  @Column(name = "performed_at", insertable = false, updatable = false)
  public LocalDateTime performedAt;

  /**
   * Tạo một dòng nhật ký; {@code actor} null = hệ thống (SQL_v4.1 bỏ cột actor_type: user_id NULL = hệ thống).
   *
   * @param actor    id người làm; null = hệ thống
   * @param action   loại hành động, vd LOGIN
   * @param entity   loại đối tượng bị tác động, vd user
   * @param entityId id đối tượng bị tác động
   * @param detail   ghi chú (lưu vào new_value)
   * @return dòng nhật ký chưa lưu
   */
  public static AuditLogEntity of(Integer actor, String action, String entity, long entityId, String detail) {
    var log = new AuditLogEntity();
    log.userId = actor;
    log.actionType = action;
    log.entityAffected = entity;
    log.entityId = entityId;
    log.newValue = detail;
    return log;
  }
}
