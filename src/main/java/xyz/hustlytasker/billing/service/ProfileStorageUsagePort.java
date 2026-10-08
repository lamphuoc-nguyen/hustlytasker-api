package xyz.hustlytasker.billing.service;

import java.util.Collection;

/**
 * Bytes a module stores per AGENCY (Profile) rather than per workspace — HQ files. Counted into the plan's storage next
 * to {@link StorageUsagePort}'s workspace bytes. Implemented by the module that stores them; `billing` never reads their
 * tables.
 */
public interface ProfileStorageUsagePort {

    long liveBytes(Collection<String> profileIds);
}
