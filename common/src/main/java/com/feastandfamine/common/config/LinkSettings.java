package com.feastandfamine.common.config;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * {@code link.yaml}: what a linked server shows on its website. The link itself is the token that
 * {@code /faf link setup} saves; without one nothing is ever sent.
 *
 * @param apiUrl  where it is sent, without a slash at the end
 * @param timings how long states last, and when champions and surges can come
 * @param drops   loot, champion weapons and bounties
 * @param creatures how strong Blighted Creatures and champions are, and what they can do
 * @param world   the state right now, its tier and age, a surge and a champion
 */
public record LinkSettings(URI apiUrl, boolean timings, boolean drops, boolean creatures, boolean world) {

    public static final String DEFAULT_API_URL = "https://api.hungernet.dev/api/v1";
    public static final LinkSettings DEFAULT = new LinkSettings(URI.create(DEFAULT_API_URL), true, true, true, true);

    private static final Set<String> LOCAL = Set.of("localhost", "127.0.0.1", "[::1]");

    /**
     * The address, or null when it cannot be used. The token travels with every request, so it may
     * only go over an encrypted connection (or stay on this machine, for development).
     */
    static URI address(String value) {
        URI uri;
        try {
            uri = URI.create(value.trim().replaceAll("/+$", ""));
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return null;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean safe = scheme.equals("https") || scheme.equals("http") && LOCAL.contains(uri.getHost().toLowerCase(Locale.ROOT));
        return safe ? uri : null;
    }
}
