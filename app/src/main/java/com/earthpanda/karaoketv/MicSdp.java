package com.earthpanda.karaoketv;

/** Only negotiate a single upstream audio track on the same LAN as the HTTPS connection. */
final class MicSdp {
    static String filter(String description, String address, boolean offer) {
        boolean audio = false, direction = false, candidate = false;
        StringBuilder out = new StringBuilder();
        for (String line : description.split("\\r?\\n")) {
            if (line.isEmpty()) continue;
            if (line.startsWith("m=")) {
                if (audio || !line.startsWith("m=audio ")) throw new IllegalArgumentException();
                audio = true;
            }
            if (line.equals(offer ? "a=sendonly" : "a=recvonly")) direction = true;
            if (line.startsWith("a=candidate:")) {
                String[] parts = line.split(" +");
                if (parts.length < 8 || !parts[4].equals(address) || !parts[2].equalsIgnoreCase("udp")
                        || !parts[7].equals("host")) continue;
                candidate = true;
            }
            if (line.startsWith("a=remote-candidates:")) continue;
            out.append(line).append("\r\n");
        }
        // A phone may hide its address behind mDNS. It can still initiate checks to the TV.
        if (!audio || !direction || (!offer && !candidate)) throw new IllegalArgumentException();
        return out.toString();
    }
}
