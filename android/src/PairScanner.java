package studio.prism.deck;

import android.Manifest;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.ColorDrawable;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

// P0-04 Offline Camera2 (YUV_420_888) + pinned ZXing core-3.5.3.jar QR scanner:
// - Reuses pre-allocated Y-plane & tight luminance byte buffers across frames (zero per-frame byte[] GC!).
// - Aspect-preserving TextureView transform (zero stretching).
// - Outer 24dp ScanOverlayView ONLY (100% transparent center window, zero dim mask, zero scan beam, zero Y-plane pollution).
public final class PairScanner {
    public interface Listener {
        void onUriScanned(String rawUri);
    }

    private static final Map<DecodeHintType, Object> HINTS;
    static {
        Map<DecodeHintType, Object> m = new EnumMap<>(DecodeHintType.class);
        m.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        m.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        m.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        HINTS = Collections.unmodifiableMap(m);
    }

    // Reusable scratch buffers for zero-GC camera frame decoding (P0-04).
    public static final class YuvScratchBuffer {
        byte[] rawY;
        byte[] tightY;
        final MultiFormatReader reader = new MultiFormatReader();

        public YuvScratchBuffer() {
            reader.setHints(HINTS);
        }

        public byte[] ensureRaw(int minLen) {
            if (rawY == null || rawY.length < minLen) rawY = new byte[minLen];
            return rawY;
        }

        public byte[] ensureTight(int minLen) {
            if (tightY == null || tightY.length < minLen) tightY = new byte[minLen];
            return tightY;
        }
    }

    // Pure-Java testable Y-plane rowStride + cropRect extractor using reusable scratch buffer.
    public static String decodeYuvPlane(byte[] yRowMajor, int rowStride, int width, int height,
                                        int cropLeft, int cropTop, int cropWidth, int cropHeight,
                                        YuvScratchBuffer scratch) {
        if (yRowMajor == null || width <= 0 || height <= 0 || rowStride < width) return null;
        int left = Math.max(0, Math.min(cropLeft, width - 1));
        int top = Math.max(0, Math.min(cropTop, height - 1));
        int cw = Math.max(1, Math.min(cropWidth, width - left));
        int ch = Math.max(1, Math.min(cropHeight, height - top));

        byte[] tight = scratch != null ? scratch.ensureTight(cw * ch) : new byte[cw * ch];
        for (int row = 0; row < ch; row++) {
            int srcOff = (top + row) * rowStride + left;
            if (srcOff + cw > yRowMajor.length) return null;
            System.arraycopy(yRowMajor, srcOff, tight, row * cw, cw);
        }
        MultiFormatReader reader = scratch != null ? scratch.reader : createReader();
        return decodeTightLuminance(tight, cw, ch, reader);
    }

    public static String decodeYuvPlane(byte[] yRowMajor, int rowStride, int width, int height,
                                        int cropLeft, int cropTop, int cropWidth, int cropHeight) {
        return decodeYuvPlane(yRowMajor, rowStride, width, height, cropLeft, cropTop, cropWidth, cropHeight, null);
    }

    private static MultiFormatReader createReader() {
        MultiFormatReader r = new MultiFormatReader();
        r.setHints(HINTS);
        return r;
    }

    public static String decodeTightLuminance(byte[] yTight, int width, int height) {
        return decodeTightLuminance(yTight, width, height, createReader());
    }

    public static String decodeTightLuminance(byte[] yTight, int width, int height, MultiFormatReader reader) {
        if (yTight == null || yTight.length < width * height) return null;
        try {
            PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                    yTight, width, height, 0, 0, width, height, false);
            BinaryBitmap bmp = new BinaryBitmap(new HybridBinarizer(source));
            Result res = reader.decodeWithState(bmp);
            return res == null ? null : res.getText();
        } catch (NotFoundException e) {
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            reader.reset();
        }
    }

    private final Main activity;
    private final Listener listener;
    private final YuvScratchBuffer frameScratch = new YuvScratchBuffer();
    private Dialog dialog;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private final AtomicBoolean decoded = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private Size previewSize = new Size(1280, 720);

    public PairScanner(Main activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    public void show() {
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = activity.col();
        root.setBackgroundColor(Tokens.SHELL_BG);

        LinearLayout topBar = activity.pad(activity.row(), 12, 8);
        View back = activity.glyphButton("back", "关闭扫码", Tokens.SHELL_INK, this::dismiss);
        topBar.addView(back);
        activity.space(topBar, 6);
        activity.stretch(topBar, activity.text("扫描配对二维码", 18, Tokens.SHELL_INK, true));
        TextView pasteBtn = activity.pad(activity.text("粘贴链接", 14, Tokens.SHELL_ACCENT, true), 10, 12);
        pasteBtn.setMinHeight(activity.dp(Tokens.TOUCH_MIN_DP));
        pasteBtn.setGravity(Gravity.CENTER);
        pasteBtn.setOnClickListener(v -> pasteFromClipboard());
        topBar.addView(pasteBtn);
        root.addView(topBar, Main.W, Main.H);

        // Camera preview with outer 24dp ScanOverlayView ONLY (100% transparent center, zero dim scrim).
        FrameLayout camBox = new FrameLayout(activity);
        camBox.setBackgroundColor(0xFF07090D);
        TextureView preview = new TextureView(activity);
        camBox.addView(preview, new FrameLayout.LayoutParams(Main.W, Main.W));
        ScanOverlayView overlay = new ScanOverlayView(activity);
        camBox.addView(overlay, new FrameLayout.LayoutParams(Main.W, Main.W));
        root.addView(camBox, new LinearLayout.LayoutParams(Main.W, 0, 1f));

        // Strict out-of-frame status strip (NEVER overlays the QR scanning window).
        LinearLayout infoStrip = activity.pad(activity.row(), 16, 10);
        infoStrip.setBackgroundColor(Tokens.SHELL_SURFACE);
        infoStrip.addView(activity.icon("qr", Tokens.SHELL_ACCENT), activity.dp(18), activity.dp(18));
        activity.space(infoStrip, 8);
        TextView guide = activity.text("对准桌面 M 级配对码（60 秒有效 · 码外校验别名与指纹）", 13, Tokens.SHELL_MUTED, false);
        activity.stretch(infoStrip, guide);
        root.addView(infoStrip, Main.W, Main.H);

        LinearLayout manualBox = activity.pad(activity.col(), 16, 12);
        manualBox.setBackgroundColor(Tokens.SHELL_SURFACE);
        EditText uriInput = activity.input("或粘贴 alicewatch://pair?v=2&...");
        uriInput.setMinHeight(activity.dp(Tokens.TOUCH_MIN_DP));
        manualBox.addView(uriInput, Main.W, Main.H);
        activity.gap(manualBox, 10);
        TextView submit = activity.button("校验 Ed25519 签名并配对", true, () -> {
            String raw = uriInput.getText().toString().trim();
            if (raw.isEmpty()) {
                activity.toast("请输入或粘贴配对链接");
                return;
            }
            deliver(raw);
        });
        manualBox.addView(submit, Main.W, Main.H);
        root.addView(manualBox, Main.W, Main.H);

        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> stopCamera());
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Tokens.SHELL_BG));
            w.setLayout(Main.W, Main.W);
        }
        dialog.show();

        boolean hasCam = activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY);
        boolean granted = activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        if (!hasCam) {
            guide.setText("未检测到摄像头，请粘贴桌面配对链接");
        } else if (!granted) {
            guide.setText("需要相机权限以离线扫码，也可直接粘贴配对链接");
            activity.requestPermissions(new String[]{Manifest.permission.CAMERA}, Main.REQ_CAMERA_PAIR);
        } else {
            preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                    applyAspectTransform(preview, width, height);
                    startCamera(preview);
                }
                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                    applyAspectTransform(preview, width, height);
                }
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    stopCamera();
                    return true;
                }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
            });
            if (preview.isAvailable()) {
                applyAspectTransform(preview, preview.getWidth(), preview.getHeight());
                startCamera(preview);
            }
        }
    }

    private void applyAspectTransform(TextureView view, int viewWidth, int viewHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || previewSize == null) return;
        // Portrait sensor aspect: swap preview width/height for display ratio calculation
        float bufW = previewSize.getHeight();
        float bufH = previewSize.getWidth();
        float scaleX = 1f, scaleY = 1f;
        float viewRatio = (float) viewWidth / (float) viewHeight;
        float bufRatio = bufW / bufH;
        if (viewRatio > bufRatio) {
            scaleY = viewRatio / bufRatio;
        } else {
            scaleX = bufRatio / viewRatio;
        }
        Matrix m = new Matrix();
        m.setScale(scaleX, scaleY, viewWidth * 0.5f, viewHeight * 0.5f);
        view.setTransform(m);
    }

    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                    String s = clip.getItemAt(0).getText().toString().trim();
                    if (s.startsWith("alicewatch://pair")) {
                        deliver(s);
                        return;
                    }
                }
            }
            activity.toast("剪贴板中未找到 alicewatch://pair 链接");
        } catch (Exception e) {
            activity.toast("无法读取剪贴板");
        }
    }

    private void deliver(String raw) {
        if (!decoded.compareAndSet(false, true)) return;
        dismiss();
        activity.main.post(() -> listener.onUriScanned(raw));
    }

    public void dismiss() {
        stopCamera();
        if (dialog != null && dialog.isShowing()) {
            try { dialog.dismiss(); } catch (Exception ignored) {}
        }
    }

    private void startCamera(TextureView preview) {
        if (closed.get()) return;
        try {
            CameraManager cm = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return;
            String backId = null;
            for (String id : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    backId = id;
                    break;
                }
                if (backId == null) backId = id;
            }
            if (backId == null) return;

            CameraCharacteristics ch = cm.getCameraCharacteristics(backId);
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size chosen = new Size(1280, 720);
            if (map != null) {
                Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                if (sizes != null) {
                    for (Size sz : sizes) {
                        if (sz.getWidth() >= 640 && sz.getWidth() <= 1280 && sz.getHeight() >= 480 && sz.getHeight() <= 960) {
                            chosen = sz;
                            break;
                        }
                    }
                }
            }
            previewSize = chosen;
            activity.main.post(() -> applyAspectTransform(preview, preview.getWidth(), preview.getHeight()));

            cameraThread = new HandlerThread("AliceQrCamera");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());

            imageReader = ImageReader.newInstance(chosen.getWidth(), chosen.getHeight(), ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(this::onFrameAvailable, cameraHandler);

            final SurfaceTexture st = preview.getSurfaceTexture();
            if (st == null) return;
            st.setDefaultBufferSize(chosen.getWidth(), chosen.getHeight());
            final Surface previewSurface = new Surface(st);

            cm.openCamera(backId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    if (closed.get()) { camera.close(); return; }
                    cameraDevice = camera;
                    try {
                        Surface readerSurface = imageReader.getSurface();
                        CaptureRequest.Builder req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        req.addTarget(previewSurface);
                        req.addTarget(readerSurface);
                        req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        camera.createCaptureSession(Arrays.asList(previewSurface, readerSurface),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession session) {
                                        if (closed.get()) return;
                                        captureSession = session;
                                        try {
                                            session.setRepeatingRequest(req.build(), null, cameraHandler);
                                        } catch (Exception ignored) {}
                                    }
                                    @Override public void onConfigureFailed(CameraCaptureSession session) {}
                                }, cameraHandler);
                    } catch (Exception ignored) {}
                }
                @Override public void onDisconnected(CameraDevice camera) { camera.close(); }
                @Override public void onError(CameraDevice camera, int error) { camera.close(); }
            }, cameraHandler);
        } catch (Exception e) {
            SafeLog.event("WARN", "camera_open_failed", "", "", "LOCAL", "/scan", 500, 0, "camera_error");
        }
    }

    private void onFrameAvailable(ImageReader reader) {
        Image img = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null || decoded.get() || closed.get()) return;
            Image.Plane yPlane = img.getPlanes()[0];
            ByteBuffer buf = yPlane.getBuffer();
            int rowStride = yPlane.getRowStride();
            int w = img.getWidth();
            int h = img.getHeight();
            Rect crop = img.getCropRect();
            int cw = crop != null ? crop.width() : w;
            int ch = crop != null ? crop.height() : h;
            int cLeft = crop != null ? crop.left : 0;
            int cTop = crop != null ? crop.top : 0;

            int rem = buf.remaining();
            byte[] yBytes = frameScratch.ensureRaw(rem);
            buf.get(yBytes, 0, rem);

            String text = decodeYuvPlane(yBytes, rowStride, w, h, cLeft, cTop, cw, ch, frameScratch);
            if (text != null && text.startsWith("alicewatch://pair")) {
                deliver(text);
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) {
                try { img.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void stopCamera() {
        closed.set(true);
        try { if (captureSession != null) captureSession.close(); } catch (Exception ignored) {}
        try { if (cameraDevice != null) cameraDevice.close(); } catch (Exception ignored) {}
        try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) {}
        captureSession = null; cameraDevice = null; imageReader = null;
        if (cameraThread != null) {
            try { cameraThread.quitSafely(); } catch (Exception ignored) {}
            cameraThread = null; cameraHandler = null;
        }
    }
}
