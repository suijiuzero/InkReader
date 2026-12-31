package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class VoiceLanDiscoveryTest {
    @Test fun hotspotSubnetAndAddressMigration() {
        val old = VoiceSubnet("192.168.43.1", 24, "ap0")
        val fresh = VoiceSubnet("10.42.7.66", 24, "wlan1")
        assertEquals("192.168.43.255", old.broadcast())
        assertEquals("10.42.7.255", fresh.broadcast())
        assertEquals(253, old.peers().size)
        assertTrue(old.contains("192.168.43.10"))
        assertFalse(fresh.contains("192.168.43.10"))
        assertTrue(fresh.peers().contains("10.42.7.99"))
        assertFalse(fresh.peers().contains("10.42.7.66"))
        assertFalse(fresh.peers().contains("10.42.7.255"))
        assertNotEquals(VoiceLanState(listOf(old),false,1,emptyMap()).fingerprint,
            VoiceLanState(listOf(fresh),false,2,emptyMap()).fingerprint)
    }
    @Test fun narrowAndLargePrivateSubnetStayBounded() {
        val narrow=VoiceSubnet("192.168.12.130",25)
        assertEquals("192.168.12.255",narrow.broadcast())
        assertEquals(125,narrow.peers().size)
        assertFalse(narrow.contains("192.168.12.12"))
        val large=VoiceSubnet("172.20.7.22",16)
        assertEquals("172.20.255.255",large.broadcast())
        assertTrue(large.contains("172.20.9.2"))
        assertEquals(253,large.peers().size)
        assertTrue(large.peers().all { it.startsWith("172.20.7.") })
        assertFalse(VoiceSubnet("198.18.0.1",30).usable)
        assertFalse(VoiceSubnet("8.8.8.8",24).usable)
    }
    @Test fun physicalInterfacesExcludeVpnAndCarrier() {
        for(n in listOf("wlan0","wlan1","ap0","softap0","eth0","rndis0")) assertTrue(n,physicalVoiceInterface(n))
        for(n in listOf("tun0","utun1","rmnet_data0","ppp0","ipsec0","ccmni0","clat4","lo")) assertFalse(n,physicalVoiceInterface(n))
        val subnet=VoiceSubnet("10.42.7.66",24)
        assertNotEquals(VoiceLanState(listOf(subnet),false,1,emptyMap()).fingerprint,
            VoiceLanState(listOf(subnet),true,1,emptyMap()).fingerprint)
    }
    @Test fun proofVectorBindsIdentityNonceAndAddress() {
        val key="0123456789ABCDEF";val nonce="b".repeat(32);val id="a".repeat(32)
        val proof=voiceLocateProof(key,nonce,id,"192.168.43.10",37262)
        assertEquals("b4d291f6b029f1652b7b47b4a3645b6104afdc6cb560b44d5225177e691fe38e",proof)
        assertNotEquals(proof,voiceLocateProof(key,nonce,id,"192.168.43.11",37262))
        assertNotEquals(proof,voiceLocateProof(key,nonce,id,"192.168.43.10",18762))
        assertNotEquals(proof,voiceLocateProof(key,"c".repeat(32),id,"192.168.43.10",37262))
        assertNotEquals(proof,voiceLocateProof("FEDCBA9876543210",nonce,id,"192.168.43.10",37262))
    }
}
