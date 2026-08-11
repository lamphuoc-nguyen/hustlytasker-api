package xyz.hustlytasker.tenant.util;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the legacy "Tháng M/YYYY" display-name convention into a structured (month, year) cycle.
 * Only used at Workspace-creation time to best-effort populate {@code cycleMonth}/{@code cycleYear}
 * (V4 migration) — rollover itself trusts those structured columns, not this parser, once set.
 */
public final class WorkspaceCycleParser {

    private static final Pattern PATTERN = Pattern.compile("^Tháng (\\d{1,2})/(\\d{4})$");

    private WorkspaceCycleParser() {
    }

    public record Cycle(int month, int year) {
    }

    public static Optional<Cycle> parse(String name) {
        if (name == null) {
            return Optional.empty();
        }
        Matcher matcher = PATTERN.matcher(name);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        int month = Integer.parseInt(matcher.group(1));
        int year = Integer.parseInt(matcher.group(2));
        if (month < 1 || month > 12) {
            return Optional.empty();
        }
        return Optional.of(new Cycle(month, year));
    }

    public static String displayName(int month, int year) {
        return "Tháng " + month + "/" + year;
    }
}
