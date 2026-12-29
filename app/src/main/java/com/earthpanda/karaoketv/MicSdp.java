package com.earthpanda.karaoketv;

/** Only one upstream audio track and the local control channel. */
final class MicSdp {
    static String filter(String description, String address, boolean offer) {
        return filter(description, address, offer, false);
    }

    static String filter(String description, String address, boolean offer, boolean songs) {
        boolean audio = false, control = false, direction = false, candidate = false;
        StringBuilder out = new StringBuilder();
        for (String line : description.split("\\r?\\n")) {
            if (line.isEmpty()) continue;
            if (line.indexOf('\r') >= 0 || line.indexOf('\0') >= 0) throw new IllegalArgumentException();
            if (line.startsWith("m=")) {
                if (!songs && !audio && line.startsWith("m=audio ")) audio = true;
                else if ((songs || audio) && !control && line.matches("m=application [0-9]+ UDP/DTLS/SCTP webrtc-datachannel"))
                    control = true;
                else throw new IllegalArgumentException();
            }
            if (!control && line.matches("a=(sendonly|recvonly|sendrecv|inactive)")) {
                if (!audio || direction || !line.equals(offer ? "a=sendonly" : "a=recvonly"))
                    throw new IllegalArgumentException();
                direction = true;
            }
            if (line.startsWith("a=candidate:")) {
                // The phone initiates ICE using only the TV's LAN address. Never let
                // the hosted mailbox supply a remote destination for the receiver.
                if (offer) continue;
                String[] parts = line.split(" +");
                if (parts.length < 8 || !parts[4].equals(address) || !parts[2].equalsIgnoreCase("udp")
                        || !parts[6].equals("typ") || !parts[7].equals("host")) continue;
                candidate = true;
            }
            if (line.startsWith("a=remote-candidates:")) continue;
            out.append(line).append("\r\n");
        }
        // A phone may hide its address behind mDNS. It can still initiate checks to the TV.
        if ((!songs && (!audio || !direction)) || (!offer && !candidate) || !control) throw new IllegalArgumentException();
        return out.toString();
    }
}
