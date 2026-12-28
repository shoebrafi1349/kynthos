package app.kynthos.stream.nvstream.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.io.FileNotFoundException;
import java.io.IOException;

public class BitrateAnswerTest {
    @Test
    public void aHostWithoutTheCommandIsToldApartFromARefusal() {
        assertThrows(FileNotFoundException.class,
                () -> NvHTTP.checkBitrateAnswer("HTTP/1.1 404 Not Found\r\n\r\n"));
        HostHttpResponseException e = assertThrows(HostHttpResponseException.class,
                () -> NvHTTP.checkBitrateAnswer("HTTP/1.1 401 Unauthorized\r\n\r\n"));
        assertEquals(401, e.getErrorCode());
    }

    @Test
    public void aCutOffAnswerIsAPlainError() {
        assertThrows(IOException.class, () -> NvHTTP.checkBitrateAnswer(""));
        assertThrows(IOException.class, () -> NvHTTP.checkBitrateAnswer("HTTP/1.1 200 OK\r\n\r\n"));
    }
}
