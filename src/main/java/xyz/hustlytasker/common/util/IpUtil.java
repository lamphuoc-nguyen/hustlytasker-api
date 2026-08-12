package xyz.hustlytasker.common.util;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;

public class IpUtil {

    private IpUtil() {
        // Utility class
    }

    /**
     * Chỉ tin header X-Forwarded-For khi request đến trực tiếp từ một proxy nội bộ
     * (loopback hoặc private/site-local — đúng dải IP của reverse proxy Caddy trên
     * cùng docker network). Nếu không, client bên ngoài có thể tự set header này để
     * spoof IP và bypass rate limiting theo IP / giả mạo audit log.
     */
    public static String extractClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        if (isTrustedProxy(remoteAddr)) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                return xff.split(",")[0].trim();
            }
        }
        return remoteAddr;
    }

    private static boolean isTrustedProxy(String remoteAddr) {
        try {
            InetAddress addr = InetAddress.getByName(remoteAddr);
            return addr.isLoopbackAddress() || addr.isSiteLocalAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
