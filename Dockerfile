# --- Build stage ---
FROM eclipse-temurin:25-jdk-alpine AS build
WORKDIR /app

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline

COPY src/ src/
RUN ./mvnw -B -DskipTests package

# --- Runtime stage ---
FROM eclipse-temurin:25-jre-alpine
WORKDIR /app

# P8 Giai đoạn F — công cụ xử lý ảnh phía server (4 endpoint upload: avatar / QR / banner / logo).
#
# ⚠️ VÌ SAO CÀI QUA apk CHỨ KHÔNG DÙNG THƯ VIỆN JAVA: image runtime này là Alpine, tức musl libc.
# Mọi thư viện webp cho Java (scrimage-webp, sejda webp-imageio, ...) đều đóng gói binary native
# LINK VỚI GLIBC — chúng nạp được trên máy dev rồi CHẾT lúc chạy trong container, đúng lớp lỗi mà
# PROJECT_STATE §F01 gọi tên: "code đúng nhưng chưa bao giờ chạy trong môi trường mà nó giả định".
# Gói của Alpine thì được chính Alpine build với musl, nên nó chạy thật.
#
# ⚠️ VÌ SAO IMAGEMAGICK CHỨ KHÔNG PHẢI `libwebp-tools` TRẦN: `cwebp` một mình thiếu đúng hai thứ mà
# người dùng nhìn thấy — (1) tự xoay theo EXIF (thiếu nó thì ảnh chân dung chụp bằng điện thoại ra
# "avatar nằm nghiêng", đúng lỗi hệ cũ đã ghi hẳn chú thích để vá), và (2) cắt kiểu cover canh giữa
# (thiếu nó thì avatar/logo/banner bị méo thay vì được cắt). Xem javadoc ImageMagickMediaService.
# `imagemagick-webp` là delegate webp — thiếu nó thì `magick ... webp:out` báo "no encode delegate".
#
# OC C9 (N52): Alpine tách MỌI delegate thành gói con. Allowlist avatar (ImageMagickMediaService.ALLOWED_MIME) và review
# (ReviewMediaTypes) nhận JPEG/HEIC/HEIF/AVIF/TIFF, nên thiếu gói con = ảnh iPhone (HEIC) ra IMAGE_PROCESSING_FAILED /
# preview 1342 mà không test nào bắt được. `imagemagick-heic` mang libheif (HEIC/HEIF + AVIF), `-jpeg`, `-tiff`.
# ⚠️ Chưa build thử — chủ dự án build image rồi chạy `docker run --rm --entrypoint magick <image> -list format` và đối chiếu
# JPEG/PNG/GIF/WEBP/HEIC/AVIF/TIFF/BMP đều có cờ đọc (r) — xem ImageMagickLiveTest.
RUN apk add --no-cache imagemagick imagemagick-webp imagemagick-heic imagemagick-jpeg imagemagick-tiff

RUN addgroup -S spring && adduser -S spring -G spring
COPY --from=build /app/target/*.jar app.jar
RUN mkdir -p logs && chown -R spring:spring /app
USER spring
# 2026-09-11 — đây là image PROD. Không có dòng này thì chạy container mà quên SPRING_PROFILES_ACTIVE sẽ rơi về
# profile `local` (mặc định của application.yml, dành cho dev và cả suite test): JWT secret dev-only ai đọc repo
# cũng biết, email/integration/review/media/billing đều là bản giả. Với `prod`, thiếu biến bắt buộc là boot
# fail-fast kèm tên biến. docker-compose.local.yml đặt SPRING_PROFILES_ACTIVE=local tường minh nên vẫn chạy như cũ
# (environment của container thắng ENV của image). Ghim bởi ProdProfileSafeDefaultsTest.
ENV SPRING_PROFILES_ACTIVE=prod
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
