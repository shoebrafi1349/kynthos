package app.kynthos.home;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Scans the QR code Kynthos shows on the PC ("Connect a device"). The camera is only asked for
 * here, and only on a phone; a phone without a camera, or a person who says no, still has the
 * 6 numbers. Returns the scanned {@code fitremote://pair} link in {@link #EXTRA_LINK}.
 */
public class QrScanActivity extends AppCompatActivity {
    public static final String EXTRA_LINK = "link";
    private static final int ASK_CAMERA = 71;

    private final ExecutorService analysis = Executors.newSingleThreadExecutor();
    private final QRCodeReader reader = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    private PreviewView preview;
    private TextView message;
    private volatile boolean done;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(KynthosUi.PAGE);
        preview = new PreviewView(this);
        root.addView(preview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        message = KynthosUi.text(this, prompt(), 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 3);
        message.setGravity(Gravity.CENTER);
        message.setBackground(KynthosUi.rounded(scrim(), 0, 12, this));
        int pad = KynthosUi.dp(this, 14);
        message.setPadding(pad, pad, pad, pad);
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        mp.setMargins(pad, KynthosUi.dp(this, 48), pad, 0);
        root.addView(message, mp);
        TextView cancel = KynthosUi.button(this, "Cancel", KynthosUi.Kind.NORMAL);
        cancel.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        cp.setMargins(pad, 0, pad, KynthosUi.dp(this, 32));
        root.addView(cancel, cp);
        setContentView(root);

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, ASK_CAMERA);
        }
    }

    /** What the top line says; a subclass for another kind of code changes it. */
    protected String prompt() {
        return "Point the camera at the code on your PC";
    }

    /** True for a code this screen takes (the PC's pairing link); a subclass takes another kind. */
    protected boolean accepts(String text) {
        return PairLink.parse(text) != null;
    }

    private static int scrim() {
        return android.graphics.Color.argb(190, 7, 6, 9);
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != ASK_CAMERA) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            message.setText("Kynthos needs the camera to scan the code. You can also type the 6 numbers instead.");
        }
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                Preview p = new Preview.Builder().build();
                p.setSurfaceProvider(preview.getSurfaceProvider());
                ImageAnalysis scan = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                scan.setAnalyzer(analysis, this::analyze);
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, p, scan);
            } catch (ExecutionException | InterruptedException | RuntimeException e) {
                message.setText("The camera did not start. You can type the 6 numbers instead.");
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void analyze(ImageProxy image) {
        try {
            if (done) return;
            ImageProxy.PlaneProxy plane = image.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            byte[] data = new byte[buf.remaining()];
            buf.get(data);
            int stride = plane.getRowStride();
            PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                    data, stride, image.getHeight(), 0, 0, Math.min(stride, image.getWidth()), image.getHeight(), false);
            Result result = reader.decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
            String text = result.getText();
            if (accepts(text)) {
                done = true;
                runOnUiThread(() -> {
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_LINK, text));
                    finish();
                });
            }
        } catch (NotFoundException | com.google.zxing.ChecksumException | com.google.zxing.FormatException ignored) {
            // No code in this frame; the next one is analysed.
        } finally {
            reader.reset();
            image.close();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        analysis.shutdown();
    }
}
