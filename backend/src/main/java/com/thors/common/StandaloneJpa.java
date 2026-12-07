package com.thors.common;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Bộ JPA nhỏ cho một DataSource, dùng khi một repository được tạo tay ngoài Spring (vd test gọi
 * {@code new WarehouseStore(jdbc)}). Khi chạy ứng dụng, Spring Boot tự dựng JPA và tiêm repository,
 * lớp này không được dùng tới.
 *
 * <p>Mỗi DataSource chỉ dựng một lần rồi nhớ lại. Mỗi lời gọi repository tự mở transaction riêng nếu
 * chưa có (giống JdbcTemplate tự commit từng câu).
 */
public final class StandaloneJpa {
  private static final Map<DataSource, AnnotationConfigApplicationContext> CONTEXTS = new ConcurrentHashMap<>();

  private StandaloneJpa() {}

  /** Bean (repository hoặc nhóm repository) của bộ JPA dựng trên {@code dataSource}. */
  public static <T> T bean(DataSource dataSource, Class<T> type) {
    // JdbcTemplate giả (mock) trong unit test không có DataSource: không có JPA, repository chỉ đọc được.
    if (dataSource == null) return null;
    return CONTEXTS.computeIfAbsent(dataSource, StandaloneJpa::start).getBean(type);
  }

  /**
   * Bộ quản lý transaction đi cùng bộ JPA trên {@code dataSource}. Code tự mở transaction quanh các
   * repository tạo tay phải dùng bộ này (JPA không chạy được bên trong DataSourceTransactionManager).
   */
  public static PlatformTransactionManager transactions(DataSource dataSource) {
    return bean(dataSource, PlatformTransactionManager.class);
  }

  private static AnnotationConfigApplicationContext start(DataSource dataSource) {
    var context = new AnnotationConfigApplicationContext();
    context.registerBean(DataSource.class, () -> dataSource);
    context.register(
        Setup.class,
        com.thors.module.account.repository.AccountJpa.class,
        com.thors.module.warehouse.repository.WarehouseJpa.class);
    context.refresh();
    return context;
  }

  // Không gắn @Configuration: lớp này chỉ được đăng ký tay ở trên, để Spring Boot khi quét gói không lấy
  // nhầm nó thay cho cấu hình JPA của ứng dụng.
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackages = {"com.thors.module.account.repository", "com.thors.module.warehouse.repository"})
  static class Setup {
    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
      var factory = new LocalContainerEntityManagerFactoryBean();
      factory.setDataSource(dataSource);
      factory.setPackagesToScan("com.thors.module.account.entity", "com.thors.module.warehouse.entity");
      factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
      factory.setJpaPropertyMap(Map.of(
          "hibernate.hbm2ddl.auto", "none",
          // giống application.yml: LocalDateTime đọc/ghi nguyên giá trị, không đổi múi giờ
          "hibernate.type.java_time_use_direct_jdbc", "true"));
      return factory;
    }

    @Bean
    PlatformTransactionManager transactionManager(jakarta.persistence.EntityManagerFactory factory) {
      return new JpaTransactionManager(factory);
    }
  }
}
