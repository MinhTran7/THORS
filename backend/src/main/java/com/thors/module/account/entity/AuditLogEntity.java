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

  /** Một dòng nhật ký; {@code actor} null = hệ thống (thors_v4 không có cột actor_type: USER/SYSTEM suy từ user_id). */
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
