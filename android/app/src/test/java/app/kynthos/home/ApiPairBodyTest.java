package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.Map;

import org.junit.Test;

public class ApiPairBodyTest {
    @Test
    public void requestBodySendsVariantTvForTheTvApp() {
        Map<String, String> body = KynthosApi.pairRequestBody("Living room", "tv", "c0ffee", true);
        assertEquals("tv", body.get("variant"));
        assertEquals("tv", body.get("deviceKind"));
        assertEquals("c0ffee", body.get("commit"));
    }

    @Test
    public void requestBodySendsVariantPhoneEvenWhenThePhoneShowsTheTvScreen() {
        Map<String, String> body = KynthosApi.pairRequestBody("Note", "tv", "c0ffee", false);
        assertEquals("phone", body.get("variant"));
    }

    @Test
    public void codeBodyCarriesVariantAndOptionalNonce() {
        Map<String, String> tv = KynthosApi.pairCodeBody("123456", "TV", "abc", true);
        assertEquals("tv", tv.get("variant"));
        assertEquals("abc", tv.get("nonce"));
        assertEquals("123456", tv.get("code"));
        Map<String, String> phone = KynthosApi.pairCodeBody("123456", "Phone", null, false);
        assertEquals("phone", phone.get("variant"));
        assertFalse(phone.containsKey("nonce"));
    }
}
