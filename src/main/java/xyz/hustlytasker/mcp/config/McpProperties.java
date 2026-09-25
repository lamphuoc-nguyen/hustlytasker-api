package xyz.hustlytasker.mcp.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** {@code app.mcp.*} — máy chủ MCP (BG7). */
@Component
@ConfigurationProperties(prefix = "app.mcp")
@Getter
@Setter
public class McpProperties {

    /** Trần request mỗi phút cho MỘT token (D-BG7-12). */
    private int callsPerMinute = 60;
}
