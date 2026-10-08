package xyz.hustlytasker.client.service;

import xyz.hustlytasker.client.entity.BrandFolder;

/**
 * V57 — the pure write gate for {@link BrandFolder}, the same boundary {@link ClientAdminService} draws for clients:
 * the {@code crm} module decides who may do what and this module owns the rows.
 *
 * <p>Every method here assumes its caller has already checked access and that the folder belongs to the profile it
 * names — the guards live in {@code crm.ClientService}, not in a second, drifting copy here.
 */
public interface BrandFolderAdminService {

    BrandFolder create(String profileId, String name, String createdById);

    void rename(String folderId, String name);

    /**
     * Deletes the heading only. The brands under it go back to the tree's top level, which the schema does with
     * {@code ON DELETE SET NULL} rather than a loop that could half-finish.
     */
    void delete(String folderId);
}
