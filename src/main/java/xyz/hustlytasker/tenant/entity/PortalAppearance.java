package xyz.hustlytasker.tenant.entity;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Velox "Client portal appearance" (VX-D20, 2026-09-20): how an agency's client portal looks, stored as keys of
 * {@link Profile#getSettings()} next to the older {@code portalAccent}. Not a table of its own — every key belongs to
 * the agency (Profile), the same owner as the logo and accent the portal already shows.
 *
 * <p>Read tolerantly (a missing or wrong-shaped key is the default) and written by MERGING single keys — the jsonb map
 * also holds keys this code doesn't own ({@code theme}, {@code language}), which must survive every write.
 *
 * @param accent             {@code #rgb}/{@code #rrggbb}, or null for the default colour
 * @param theme              what a client sees the first time they open the portal; they can switch after
 * @param showProjectHeader  the greeting + "N pieces are ready" block above the portal's list
 * @param headerCollapsed    that block starts folded to one line (a returning client goes straight to the work)
 * @param showAgencyBranding the agency's logo and name in the portal's top bar (off = the neutral product mark)
 */
public record PortalAppearance(
        String accent,
        Theme theme,
        boolean showProjectHeader,
        boolean headerCollapsed,
        boolean showAgencyBranding
) {

    public enum Theme { LIGHT, DARK }

    public static final String ACCENT_KEY = "portalAccent";
    public static final String THEME_KEY = "portalTheme";
    public static final String SHOW_PROJECT_HEADER_KEY = "portalShowProjectHeader";
    public static final String HEADER_COLLAPSED_KEY = "portalHeaderCollapsed";
    public static final String SHOW_AGENCY_BRANDING_KEY = "portalShowAgencyBranding";

    private static final Pattern ACCENT_PATTERN = Pattern.compile("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$");

    public static PortalAppearance read(Map<String, Object> settings) {
        Map<String, Object> s = settings == null ? Map.of() : settings;
        Object accent = s.get(ACCENT_KEY);
        return new PortalAppearance(
                accent instanceof String a && ACCENT_PATTERN.matcher(a).matches() ? a : null,
                parseTheme(s.get(THEME_KEY)),
                flag(s.get(SHOW_PROJECT_HEADER_KEY), true),
                flag(s.get(HEADER_COLLAPSED_KEY), false),
                flag(s.get(SHOW_AGENCY_BRANDING_KEY), true));
    }

    /** A new map = {@code current} with {@code key} set to {@code value}, or removed (back to default) when null. */
    public static Map<String, Object> with(Map<String, Object> current, String key, Object value) {
        Map<String, Object> merged = current == null ? new LinkedHashMap<>() : new LinkedHashMap<>(current);
        if (value == null) {
            merged.remove(key);
        } else {
            merged.put(key, value);
        }
        return merged;
    }

    /** The accent to store: a valid colour, or null (reset) for anything else — the legacy Reset behaviour. */
    public static String normalizeAccent(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        return ACCENT_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    /** The theme to store: LIGHT/DARK (any case), or null (reset) for anything else. */
    public static String normalizeTheme(String raw) {
        Theme theme = themeOrNull(raw);
        return theme == null ? null : theme.name();
    }

    private static Theme parseTheme(Object raw) {
        Theme theme = themeOrNull(raw);
        return theme == null ? Theme.LIGHT : theme;
    }

    private static Theme themeOrNull(Object raw) {
        if (!(raw instanceof String s)) {
            return null;
        }
        try {
            return Theme.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean flag(Object raw, boolean fallback) {
        return raw instanceof Boolean b ? b : fallback;
    }
}
