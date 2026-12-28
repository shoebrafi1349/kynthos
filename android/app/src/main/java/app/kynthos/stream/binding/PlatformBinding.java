package app.kynthos.stream.binding;

import android.content.Context;

import app.kynthos.stream.binding.audio.AndroidAudioRenderer;
import app.kynthos.stream.binding.crypto.AndroidCryptoProvider;
import app.kynthos.stream.nvstream.av.audio.AudioRenderer;
import app.kynthos.stream.nvstream.http.PairingCryptoProvider;

public class PlatformBinding {
    public static PairingCryptoProvider getCryptoProvider(Context c) {
        return new AndroidCryptoProvider(c);
    }
}
