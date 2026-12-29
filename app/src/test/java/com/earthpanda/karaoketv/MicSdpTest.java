package com.earthpanda.karaoketv;

import org.junit.Test;
import static org.junit.Assert.*;

public class MicSdpTest {
    private static final String IP = "192.168.1.22";
    private static final String OFFER = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=sendonly\r\n";
    private static final String ANSWER = OFFER.replace("sendonly", "recvonly");
    private static final String LAN = "a=candidate:1 1 UDP 100 192.168.1.22 3123 typ host\r\n";
    private static final String MIX = "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\na=sctp-port:5000\r\n";

    @Test public void ordersNeverNegotiateAudioOrLeakExtraCandidates() {
        assertEquals(MIX, MicSdp.filter(MIX + LAN,"",true,true));
        assertEquals(MIX + LAN, MicSdp.filter(MIX + LAN + LAN.replace(IP,"192.168.1.31"),IP,false,true));
        assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(MIX,"",true));
        assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(OFFER + MIX,"",true,true));
        assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(MIX + MIX,"",true,true));
        assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(MIX,IP,false,true));
    }

    @Test public void hostedPairingOnlyExposesTheReceiversLanCandidate() {
        String external = LAN.replace(IP, "203.0.113.1");
        assertEquals(OFFER + MIX, MicSdp.filter(OFFER + external + MIX + LAN, "", true));
        assertEquals(ANSWER + LAN + MIX, MicSdp.filter(ANSWER + LAN + MIX + external, IP, false));
        assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(ANSWER + MIX + external, IP, false));
    }

    @Test public void hostedPairingRequiresOneAudioSenderAndOneControlChannel() {
        for (String bad : new String[]{ OFFER, OFFER + MIX + MIX, OFFER + MIX + "m=video 9 RTP/AVP 96",
                OFFER + "a=sendrecv\r\n" + MIX, OFFER + MIX.replace("UDP","TCP") }) {
            assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(bad, "", true));
        }
    }

    @Test public void phoneCanInitiateChecksWithHiddenAddress() {
        assertEquals(OFFER + MIX, MicSdp.filter(OFFER + LAN.replace(IP, "a-phone.local") + MIX, IP, true));
    }

    @Test public void onlySignalSelectedNetwork() {
        String other = LAN.replace(IP, "192.168.1.35") + LAN.replace("host", "relay") + LAN.replace("UDP", "tcp");
        assertEquals(ANSWER + LAN + MIX, MicSdp.filter(ANSWER + other + LAN + MIX, IP, false));
        assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(ANSWER + other + MIX, IP, false));
    }

    @Test public void rejectNonAudioAndBidirectionalOffers() {
        for (String bad : new String[]{ OFFER + "m=video 9 RTP/AVP 96", OFFER + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel",
                OFFER + OFFER, OFFER.replace("sendonly", "sendrecv") }) {
            assertThrows(IllegalArgumentException.class, () -> MicSdp.filter(bad + MIX, IP, true));
        }
    }
}
