package nz.amldock.auth;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * The network a public request came from, as the sign-in and contact limits count it.
 *
 * <p>An IPv4 address stands for itself. An IPv6 client is handed a whole /64 and can use a new
 * address from it for every request, so the prefix is what identifies it. A /48, which holds 65,536
 * of those, is easy to come by too, so {@link #site} names that as well.
 *
 * <p>Takes {@code getRemoteAddr()}, which {@code TrustedProxyConfig} has already resolved to the real
 * client behind a trusted proxy. Never the raw {@code X-Forwarded-For} header.
 */
final class RequesterKey {

    private static final String UNKNOWN = "unknown";

    private RequesterKey() {}

    static String of(String remoteAddr) {
        byte[] b = parse(remoteAddr);
        if (b == null) return UNKNOWN;
        if (b.length == 4) {
            return (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + "." + (b[3] & 0xff);
        }
        return prefix(b, 4) + ":/64";
    }

    /** The /48 an IPv6 address belongs to, or null for anything else. */
    static String site(String remoteAddr) {
        byte[] b = parse(remoteAddr);
        return b == null || b.length == 4 ? null : prefix(b, 3) + ":/48";
    }

    /** The address as 4 or 16 bytes, or null when it is not a literal address. */
    private static byte[] parse(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isBlank()) return null;
        // Only a literal address may reach getByName: anything else would be a DNS lookup.
        String literal = remoteAddr.trim();
        int zone = literal.indexOf('%');
        if (zone >= 0) literal = literal.substring(0, zone);
        if (!literal.matches("[0-9.]+|[0-9a-fA-F:.]*:[0-9a-fA-F:.]*")) return null;
        try {
            // An IPv4-mapped IPv6 address comes back as its IPv4 four bytes.
            return InetAddress.getByName(literal).getAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private static String prefix(byte[] b, int groups) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < groups * 2; i += 2) {
            out.append(Integer.toHexString((b[i] & 0xff) << 8 | (b[i + 1] & 0xff))).append(':');
        }
        return out.toString();
    }
}
