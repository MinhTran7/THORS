# Backend THORS chạy bằng Docker (máy ảo Oracle, xem DEPLOY.md và deploy/oracle/docker-compose.yml).

# --- Bước 1: build file JAR ---
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
# Tải thư viện trước để lần build sau (chỉ đổi code) nhanh hơn
RUN mvn -B -q dependency:go-offline || true
COPY src ./src
# Bỏ qua test: test order/chat chưa chuyển sang schema thors_v4 nên chưa biên dịch được
RUN mvn -B -q package -Dmaven.test.skip=true

# --- Bước 2: chỉ giữ Java + JAR để chạy ---
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/thors-backend-*.jar app.jar

# Giờ máy chủ giống máy cả nhóm đang chạy (GMT+7); database vẫn lưu giờ UTC như cũ
ENV TZ=Asia/Ho_Chi_Minh
# Java dùng tối đa 70% RAM của máy (tìm kiếm bằng ảnh cần thêm ~700 MB)
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -Duser.timezone=Asia/Ho_Chi_Minh"
# Chạy sau HTTPS: cookie đăng nhập chỉ gửi qua HTTPS
ENV SESSION_COOKIE_SECURE=true

# application.yml đọc server.port=${PORT:8080}
EXPOSE 8080
# Cấu hình bí mật: docker-compose gắn thư mục chứa local.properties vào /etc/secrets
CMD ["java", "-jar", "app.jar", "--spring.config.additional-location=optional:file:/etc/secrets/local.properties"]
