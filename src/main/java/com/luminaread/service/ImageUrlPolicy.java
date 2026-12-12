package com.luminaread.service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Destination checks shared by images, catalogues and book downloads. */
final class ImageUrlPolicy {
    @FunctionalInterface
    interface Resolver { InetAddress[] resolve(String host) throws IOException; }

    private static final Pattern IPV4 = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}");
    private final Resolver resolver;
    private final boolean testLoopback;

    ImageUrlPolicy(Resolver resolver, boolean testLoopback) {
        this.resolver = resolver;
        this.testLoopback = testLoopback;
    }

    InetAddress[] check(URI address) throws IOException {
        return check(address, null, true);
    }

    InetAddress[] check(URI address, URI localOrigin, boolean image) throws IOException {
        Origin origin = Origin.of(address);
        if (origin == null || image && !testLoopback && origin.port() != defaultPort(origin.scheme())) {
            throw blocked();
        }
        boolean local = origin.equals(Origin.of(localOrigin));
        if (!local && !testLoopback && (isLocalName(origin.host()) || origin.host().endsWith(".internal"))) {
            throw blocked();
        }
        InetAddress[] addresses = resolver.resolve(address.getHost());
        if (addresses.length == 0) throw blocked();
        for (InetAddress ip : addresses) {
            if (!isPublic(ip) && !(local && isLocal(ip)) && !(testLoopback && ip.isLoopbackAddress())) {
                throw blocked();
            }
        }
        return addresses;
    }

    static URI localOrigin(URI address) {
        Origin origin = Origin.of(address);
        if (origin == null) return null;
        InetAddress literal = literalAddress(address.getHost());
        if (!isLocalName(origin.host()) && (literal == null || !isLocal(literal))) return null;
        return URI.create(origin.scheme() + "://" + address.getHost() + ":" + origin.port());
    }

    static boolean sameOrigin(URI first, URI second) {
        Origin origin = Origin.of(first);
        return origin != null && origin.equals(Origin.of(second));
    }

    static URI redirect(URI from, String location) throws IOException {
        if (location == null || location.isBlank()) throw blocked();
        URI next;
        try {
            // URI.resolve puts query-only references on the parent path.
            if (location.startsWith("?")) {
                String base = from.toASCIIString().split("[?#]", 2)[0];
                next = URI.create(base + location);
            } else {
                next = from.resolve(location);
            }
        } catch (IllegalArgumentException ex) {
            throw blocked();
        }
        if ("https".equalsIgnoreCase(from.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
            throw blocked();
        }
        return next;
    }

    private static boolean isLocalName(String host) {
        return host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local");
    }

    private static InetAddress literalAddress(String host) {
        try {
            if (host.startsWith("[")) {
                int scope = host.indexOf('%');
                // A bracketed address is parsed as an IPv6 literal without invoking DNS.
                return InetAddress.getByName(scope < 0 ? host : host.substring(0, scope) + "]");
            }
            if (IPV4.matcher(host).matches()) {
                String[] parts = host.split("\\.");
                byte[] bytes = new byte[4];
                for (int i = 0; i < bytes.length; i++) {
                    int part = Integer.parseInt(parts[i]);
                    if (part > 255) return null;
                    bytes[i] = (byte) part;
                }
                return InetAddress.getByAddress(bytes);
            }
        } catch (UnknownHostException ex) {
            return null;
        }
        return null;
    }

    private static boolean isLocal(InetAddress ip) {
        if (ip.isAnyLocalAddress() || ip.isMulticastAddress()) return false;
        byte[] bytes = ip.getAddress();
        return ip.isLoopbackAddress() || ip.isLinkLocalAddress() || ip.isSiteLocalAddress()
                || bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
    }

    private static boolean isPublic(InetAddress ip) {
        if (ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isSiteLocalAddress() || ip.isMulticastAddress()) return false;
        byte[] bytes = ip.getAddress();
        int first = bytes[0] & 255;
        int second = bytes[1] & 255;
        int third = bytes[2] & 255;
        if (bytes.length == 4) {
            return first != 0 && first < 224 && (first != 100 || second < 64 || second > 127)
                    && (first != 192 || second != 168 && (second != 0 || third != 0 && third != 2)
                    && (second != 88 || third != 99))
                    && (first != 198 || second != 18 && second != 19 && (second != 51 || third != 100))
                    && (first != 203 || second != 0 || third != 113);
        }
        // Admit only global IPv6 unicast and reject transition and documentation prefixes.
        return (first & 0xe0) == 0x20
                && !(first == 0x20 && second == 0x02)
                && !(first == 0x3f && second == 0xff && third < 0x10)
                && !(first == 0x20 && second == 0x01 && (third < 2 || third == 0x0d && (bytes[3] & 255) == 0xb8));
    }

    private static int defaultPort(String scheme) {
        return scheme.equals("https") ? 443 : 80;
    }

    private record Origin(String scheme, String host, int port) {
        static Origin of(URI address) {
            if (address == null || address.getScheme() == null || address.getHost() == null
                    || address.getRawUserInfo() != null || address.getPort() == 0 || address.getPort() > 65535) {
                return null;
            }
            String scheme = address.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http")) return null;
            String host = address.getHost();
            if (host.startsWith("[")) {
                InetAddress literal = literalAddress(host);
                if (literal == null) return null;
                int scope = host.indexOf('%');
                host = "[" + literal.getHostAddress() + (scope < 0 ? "]" : host.substring(scope));
            } else {
                host = host.toLowerCase(Locale.ROOT);
                if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            }
            return new Origin(scheme, host, address.getPort() == -1 ? defaultPort(scheme) : address.getPort());
        }
    }

    private static IOException blocked() {
        return new IOException("Сетевой адрес запрещён");
    }
}
