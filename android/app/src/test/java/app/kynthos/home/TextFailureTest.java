package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

/** A failed call to the PC is told in plain words: no exception text, no addresses. */
public class TextFailureTest {
    @Test
    public void networkFailuresSayThePcDidNotAnswer() {
        assertEquals(KynthosText.PC_NO_ANSWER, KynthosText.failureWords(new ConnectException("failed to connect to /192.168.1.5:47110")));
        assertEquals(KynthosText.PC_NO_ANSWER, KynthosText.failureWords(new SocketTimeoutException("timeout")));
        assertEquals(KynthosText.PC_NO_ANSWER, KynthosText.failureWords(new UnknownHostException("pc.local")));
        assertEquals(KynthosText.PC_NO_ANSWER, KynthosText.failureWords(new IOException("wrapped", new ConnectException("x"))));
    }

    @Test
    public void otherFailuresNeverShowTheirText() {
        String text = KynthosText.failureWords(new IllegalStateException("boom 10.0.0.2"));
        assertEquals(KynthosText.SOMETHING_WENT_WRONG, text);
        assertFalse(text.contains("10.0.0.2"));
    }

    @Test
    public void thePcsOwnReadableErrorIsKept() {
        assertEquals("The PC is locked", KynthosText.failureWords(new KynthosApi.ApiException(409, "The PC is locked")));
    }

    @Test
    public void aBareHttpStatusIsNotShown() {
        assertEquals(KynthosText.SOMETHING_WENT_WRONG, KynthosText.failureWords(new KynthosApi.ApiException(500, "HTTP 500")));
        assertEquals(KynthosText.SOMETHING_WENT_WRONG, KynthosText.failureWords(new KynthosApi.ApiException(500, "")));
    }

    @Test
    public void theTaskHelperUsesTheSameWordsAsTheTextHelper() {
        Throwable[] all = {
                new ConnectException("x"),
                new IllegalStateException("boom"),
                new KynthosApi.ApiException(500, "HTTP 500"),
                new KynthosApi.ApiException(409, "The PC is locked"),
        };
        for (Throwable t : all) {
            assertEquals(KynthosText.failureWords(t), KynthosTasks.failureText(t));
        }
        assertFalse(KynthosTasks.failureText(new KynthosApi.ApiException(500, "HTTP 500")).contains("HTTP"));
    }

    @Test
    public void playWithNoHostIdSaysTheRealReason() {
        assertEquals("The PC is not reachable.", KynthosText.playBlockedText(true));
        assertEquals(KynthosText.GETTING_READY, KynthosText.playBlockedText(false));
    }

    @Test
    public void theWordsHaveNoEmDash() {
        assertFalse(KynthosText.PC_NO_ANSWER.contains("\u2014"));
        assertFalse(KynthosText.SOMETHING_WENT_WRONG.contains("\u2014"));
    }
}
