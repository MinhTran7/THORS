package com.thors.module.warehouse.service;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.thors.common.ApiException;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Ảnh của module Kho (ảnh vị trí thực tế, ảnh yêu cầu xếp kệ, ảnh báo lỗi). Ảnh mới đẩy lên Cloudinary
 * (thư mục {@value #FOLDER}); mã ảnh vẫn là 32 ký tự hex + đuôi, nên các phiếu/yêu cầu lưu mã ảnh giữ nguyên.
 * Ảnh cũ đã lưu trên ổ đĩa máy chủ vẫn đọc được như trước.
 */
@Service
public class WarehousePhotos {
    static final String FOLDER = "thors/warehouse-photos";
    private static final String KEY = "[a-f0-9]{32}\\.(jpg|png|webp)";

    private final Path root;
    private final Cloudinary cloudinary;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /**
     * @param directory  thư mục ảnh cũ trên ổ đĩa
     * @param cloudinary kết nối Cloudinary (nơi lưu ảnh mới)
     */
    @org.springframework.beans.factory.annotation.Autowired
    public WarehousePhotos(
            @Value("${thors.warehouse.photo-directory:./data/warehouse-photos}") String directory,
            Cloudinary cloudinary) {
        root = Path.of(directory).toAbsolutePath().normalize();
        this.cloudinary = cloudinary;
    }

    /** Chỉ đọc ảnh trên ổ đĩa (dùng cho test, không có Cloudinary). */
    public WarehousePhotos(String directory) {
        this(directory, null);
    }

    /**
     * TẢI ẢNH KHO LÊN CLOUDINARY: chỉ nhận JPG/PNG tối đa 5 MB và 20 triệu điểm ảnh, đọc thử ảnh để loại file hỏng.
     *
     * @param file ảnh người dùng chọn
     * @return key (mã ảnh, vd abc...123.jpg) và url Cloudinary
     * @throws ApiException 400 PHOTO_SIZE / PHOTO_INVALID; 502 PHOTO_UPLOAD nếu Cloudinary lỗi
     */
    public Map<String, String> upload(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024)
            throw new ApiException(400, "PHOTO_SIZE", "Ảnh JPG/PNG tối đa 5 MB.");
        byte[] bytes;
        String ext;
        try {
            bytes = file.getBytes();
            try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException("image");
                var reader = readers.next();
                try {
                    reader.setInput(input);
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!Set.of("jpeg", "jpg", "png").contains(format)) throw new IOException("format");
                    long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                    if (pixels <= 0 || pixels > 20000000) throw new IOException("dimensions");
                    ext = format.equals("png") ? "png" : "jpg";
                    // Fully decode once to reject malformed image payloads.
                    if (reader.read(0) == null) throw new IOException("decode");
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException e) {
            throw new ApiException(400, "PHOTO_INVALID", "Không đọc được ảnh. Hãy chọn ảnh JPG/PNG.");
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        Map<?, ?> result;
        try {
            result = cloudinary.uploader().upload(bytes, ObjectUtils.asMap(
                    "folder", FOLDER,
                    "public_id", id,
                    "format", ext,
                    "overwrite", false,
                    "resource_type", "image"));
        } catch (Exception e) {
            // Ghi nguyên nhân thật (sai cloud name, sai key, mất mạng…) để dễ tìm lỗi.
            org.slf4j.LoggerFactory.getLogger(WarehousePhotos.class).warn("Upload ảnh kho lên Cloudinary lỗi: {}", e.toString());
            throw new ApiException(502, "PHOTO_UPLOAD", "Không tải được ảnh lên Cloudinary. Vui lòng thử lại.");
        }
        Object url = result == null ? null : result.get("secure_url");
        if (url == null || !url.toString().startsWith("https://"))
            throw new ApiException(502, "PHOTO_UPLOAD", "Không tải được ảnh lên Cloudinary. Vui lòng thử lại.");
        return Map.of("key", id + "." + ext, "url", url.toString());
    }

    /** Kiểm tra mã ảnh có thật (ảnh cũ trên ổ đĩa hoặc ảnh trên Cloudinary); không có thì báo 404. */
    public void existing(String key) {
        if (local(key) != null) return;
        if (!onCloud(key)) throw notFound();
    }

    /** Đường dẫn hiển thị ảnh: ảnh cũ trên ổ đĩa qua API kho, ảnh mới là link Cloudinary. */
    public String url(String key) {
        return local(key) != null ? "/api/warehouse/photos/" + key : cloudUrl(key);
    }

    /** public_id trên Cloudinary của mã ảnh; ảnh cũ trên ổ đĩa thì giữ mã ảnh như trước. */
    public String publicId(String key) {
        return local(key) != null ? key : FOLDER + "/" + key.substring(0, key.indexOf('.'));
    }

    /** Mã ảnh nằm trên Cloudinary (không phải ảnh cũ trên ổ đĩa) và máy chủ có kết nối Cloudinary. */
    public boolean onCloudinary(String key) {
        return cloudinary != null && key != null && key.matches(KEY) && local(key) == null;
    }

    /** Xóa hẳn ảnh trên Cloudinary; ảnh cũ trên ổ đĩa thì bỏ qua. Lỗi chỉ ghi log, không chặn thao tác. */
    public void deleteFromCloud(String key) {
        if (!onCloudinary(key)) return;
        try {
            cloudinary.uploader().destroy(publicId(key), ObjectUtils.asMap("resource_type", "image", "invalidate", true));
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(WarehousePhotos.class).warn("Xóa ảnh kho trên Cloudinary lỗi ({}): {}", key, e.toString());
        }
    }

    /** Ảnh cũ trên ổ đĩa; null nếu ảnh nằm trên Cloudinary. */
    public Resource resource(String key) {
        Path path = local(key);
        return path == null ? null : new FileSystemResource(path);
    }

    /**
     * Đường dẫn ảnh cũ trên ổ đĩa của mã ảnh; null nếu không có trên ổ đĩa.
     * Chặn mã ảnh sai mẫu và đường dẫn ra ngoài thư mục ảnh.
     *
     * @throws ApiException 404 nếu mã ảnh sai mẫu
     */
    private Path local(String key) {
        if (key == null || !key.matches(KEY)) throw notFound();
        Path path = root.resolve(key).normalize();
        return path.startsWith(root) && Files.isRegularFile(path) && !Files.isSymbolicLink(path) ? path : null;
    }

    /** Link https của ảnh trên Cloudinary từ mã ảnh. */
    private String cloudUrl(String key) {
        int dot = key.indexOf('.');
        return cloudinary.url().secure(true).resourceType("image").format(key.substring(dot + 1))
                .generate(FOLDER + "/" + key.substring(0, dot));
    }

    /** Ảnh có thật trên Cloudinary không (gửi yêu cầu HEAD tới link ảnh, chờ tối đa 8 giây). */
    private boolean onCloud(String key) {
        if (cloudinary == null) return false;
        try {
            var res = http.send(
                    HttpRequest.newBuilder(URI.create(cloudUrl(key)))
                            .method("HEAD", HttpRequest.BodyPublishers.noBody())
                            .timeout(Duration.ofSeconds(8))
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            return res.statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Lỗi 404 PHOTO_NOT_FOUND. */
    private static ApiException notFound() {
        return new ApiException(404, "PHOTO_NOT_FOUND", "Không tìm thấy ảnh.");
    }
}
