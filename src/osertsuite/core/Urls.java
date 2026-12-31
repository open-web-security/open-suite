package osertsuite.core;

import java.net.URI;

/** URL helpers. */
public final class Urls {
    private Urls() {}

    /**
     * {@code ref} resolved against {@code base} as RFC 3986 (section 5.2) and browsers
     * do. {@link URI#resolve} follows the older RFC 2396, which resolves a reference with
     * no path, such as {@code ?page=2}, against the base's folder: from
     * {@code http://example.com/products} it gives {@code http://example.com/?page=2}.
     * Here such a reference keeps the base's scheme, authority and path, takes its own
     * query or else the base's, and its own fragment. Every other reference is left to
     * {@link URI#resolve}.
     */
    public static URI resolve(URI base, URI ref) {
        String path = ref.getRawPath();
        if (base.isOpaque() || ref.getScheme() != null || ref.getRawAuthority() != null
                || (path != null && !path.isEmpty())) return base.resolve(ref);
        StringBuilder sb = new StringBuilder();
        if (base.getScheme() != null) sb.append(base.getScheme()).append(':');
        if (base.getRawAuthority() != null) sb.append("//").append(base.getRawAuthority());
        if (base.getRawPath() != null) sb.append(base.getRawPath());
        String query = ref.getRawQuery() != null ? ref.getRawQuery() : base.getRawQuery();
        if (query != null) sb.append('?').append(query);
        if (ref.getRawFragment() != null) sb.append('#').append(ref.getRawFragment());
        return URI.create(sb.toString());
    }
}
