package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaArtHostTest {
    @Test
    public void aPublicCoverAddressIsLoaded() {
        assertTrue(MediaArt.isWebArt("https://i.scdn.co/image/abc123"));
        assertTrue(MediaArt.isWebArt("http://8.8.8.8/cover.jpg"));
        assertTrue(MediaArt.isWebArt("https://172.32.0.1/cover.jpg"));
    }

    @Test
    public void addressesOnThisDeviceOrAPrivateNetworkAreRefused() {
        String[] refused = {
                "http://localhost/a.jpg", "http://127.0.0.1:47110/pc/info", "http://10.0.0.5/a.jpg",
                "http://192.168.1.5:47110/api", "http://172.16.0.9/a.jpg", "http://172.31.255.1/a.jpg",
                "http://169.254.1.1/a.jpg", "http://100.64.0.11:47110/pc/info", "http://printer.local/a.jpg",
                "http://[::1]/a.jpg", "http://[fd00::1]/a.jpg", "http://0.0.0.0/a.jpg"
        };
        for (String uri : refused) assertFalse(uri, MediaArt.isWebArt(uri));
    }

    @Test
    public void theEdgesOfThePrivateRangesAreExact() {
        assertFalse(MediaArt.isPrivateHost("172.15.0.1"));
        assertFalse(MediaArt.isPrivateHost("172.32.0.1"));
        assertFalse(MediaArt.isPrivateHost("100.63.0.1"));
        assertFalse(MediaArt.isPrivateHost("100.128.0.1"));
        assertTrue(MediaArt.isPrivateHost("100.64.0.1"));
        assertTrue(MediaArt.isPrivateHost("100.127.255.255"));
    }
}
