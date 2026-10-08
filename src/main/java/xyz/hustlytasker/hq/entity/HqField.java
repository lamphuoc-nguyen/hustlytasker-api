package xyz.hustlytasker.hq.entity;

/** One "Add field" pair on an HQ item, stored in the item's {@code fields} jsonb. */
public record HqField(String label, String value) {
}
