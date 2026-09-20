package xyz.hustlytasker.client.entity;

/**
 * The sidebar heading a root client sits under (V29 migration). Stored as text with a CHECK constraint, not
 * a native Postgres enum — adding a value needs the CHECK updated to match in a new migration.
 * {@code null} on {@link Client#getClientGroup()} means no group.
 */
public enum ClientGroup {
    RETAINER,
    ONE_OFF
}
