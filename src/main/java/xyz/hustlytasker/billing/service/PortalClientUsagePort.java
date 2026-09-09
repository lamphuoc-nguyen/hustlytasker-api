package xyz.hustlytasker.billing.service;

import java.util.Collection;

/** Port do {@code portal} implement: số khách hàng (distinct clientId) đang có ít nhất một ClientShareLink chưa thu hồi. */
public interface PortalClientUsagePort {

    long countActivePortalClients(Collection<String> profileIds);
}
