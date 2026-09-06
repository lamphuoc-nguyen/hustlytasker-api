package xyz.hustlytasker.media.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.media.service.PublicImageStorage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * P8 Giai đoạn F — adapter giả cho test và dev, cùng khuôn {@code FakeR2Storage} của F06.
 *
 * <p>Bật mặc định ({@code app.media.mock=true}) để một máy dev không có credential R2 vẫn chạy được
 * cả ứng dụng. Production PHẢI đặt {@code MEDIA_MOCK=false}, nếu không ảnh chỉ nằm trong RAM và biến
 * mất khi restart — xem H8.
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.media", name = "mock", havingValue = "true", matchIfMissing = true)
public class InMemoryPublicImageStorage implements PublicImageStorage {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();

    @Override
    public String putPublicImage(String key, byte[] bytes, String contentType) {
        objects.put(key, bytes);
        log.debug("media.mock.put key={} bytes={}", key, bytes.length);
        return "https://mock-media.local/" + key;
    }

    /** Chỉ dùng trong test: đọc lại byte đã ghi để kiểm nội dung thật sự là webp. */
    public byte[] get(String key) {
        return objects.get(key);
    }

    public int size() {
        return objects.size();
    }

    public void reset() {
        objects.clear();
    }
}
