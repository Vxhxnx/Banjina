package io.github.vxhxnx.banjina;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.FaceDetector;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.function.IntConsumer;

/** Ouvre la caméra avant au plus 2,5 s, cherche un visage, referme. Aucune image n'est gardée. */
class Looker {
    private static final int W = 640, H = 480;

    private final Context context;
    private HandlerThread thread;
    private Handler handler;
    private CameraDevice camera;
    private ImageReader reader;
    private IntConsumer callback;
    private int frames, turn, last = LookService.ERROR;
    private boolean done;

    Looker(Context context) {
        this.context = context.getApplicationContext();
    }

    void look(IntConsumer result) {
        callback = result;
        thread = new HandlerThread("banjina-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(() -> finish(last), 2500);
        handler.post(this::open);
    }

    private void open() {
        try {
            CameraManager manager = context.getSystemService(CameraManager.class);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_FRONT) continue;
                Integer orientation = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
                turn = orientation == null ? 270 : orientation;
                reader = ImageReader.newInstance(W, H, ImageFormat.YUV_420_888, 2);
                reader.setOnImageAvailableListener(this::onImage, handler);
                manager.openCamera(id, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice device) {
                        camera = device;
                        if (done) device.close();
                        else start();
                    }

                    @Override
                    public void onDisconnected(CameraDevice device) {
                        device.close();
                        finish(LookService.ERROR);
                    }

                    @Override
                    public void onError(CameraDevice device, int error) {
                        device.close();
                        finish(error == CameraDevice.StateCallback.ERROR_CAMERA_DISABLED
                                ? LookService.BLOCKED : LookService.ERROR);
                    }
                }, handler);
                return;
            }
            finish(LookService.ERROR);
        } catch (CameraAccessException e) {
            Log.w("Banjina", e);
            finish(e.getReason() == CameraAccessException.CAMERA_DISABLED
                    ? LookService.BLOCKED : LookService.ERROR);
        } catch (Exception e) { // permission refusée, caméra occupée…
            Log.w("Banjina", e);
            finish(LookService.ERROR);
        }
    }

    @SuppressWarnings("deprecation")
    private void start() {
        try {
            final CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(reader.getSurface());
            camera.createCaptureSession(Collections.singletonList(reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (done) return;
                            try {
                                session.setRepeatingRequest(request.build(), null, handler);
                            } catch (Exception e) {
                                finish(LookService.ERROR);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            finish(LookService.ERROR);
                        }
                    }, handler);
        } catch (Exception e) {
            Log.w("Banjina", e);
            finish(LookService.ERROR);
        }
    }

    private void onImage(ImageReader source) {
        if (done) return;
        try (Image image = source.acquireLatestImage()) {
            if (image == null) return;
            if (++frames < 6 || frames % 3 != 0) return; // laisse l'exposition se régler
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer luma = plane.getBuffer();
            int[] pixels = new int[W * H];
            long total = 0;
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    int v = luma.get(y * plane.getRowStride() + x * plane.getPixelStride()) & 0xff;
                    total += v;
                    pixels[y * W + x] = 0xff000000 | v << 16 | v << 8 | v;
                }
            }
            if (total / (W * H) < 25) {
                // Image presque noire : caméra bloquée (ou cachée) plutôt que pièce sombre.
                last = total / (W * H) < 3 ? LookService.BLOCKED : LookService.DARK;
                return;
            }
            last = LookService.NO_FACE;
            Bitmap grey = Bitmap.createBitmap(pixels, W, H, Bitmap.Config.ARGB_8888);
            // Le téléphone peut être tenu dans n'importe quel sens.
            for (int extra : new int[]{0, 90, 270, 180}) {
                if (hasFace(grey, (turn + extra) % 360)) {
                    finish(LookService.FACE);
                    return;
                }
            }
        } catch (Exception e) {
            Log.w("Banjina", e);
        }
    }

    private static boolean hasFace(Bitmap source, int degrees) {
        Matrix matrix = new Matrix();
        matrix.postRotate(degrees);
        Bitmap turned = Bitmap.createBitmap(source, 0, 0, W, H, matrix, false)
                .copy(Bitmap.Config.RGB_565, false);
        FaceDetector.Face[] faces = new FaceDetector.Face[1];
        return new FaceDetector(turned.getWidth(), turned.getHeight(), 1).findFaces(turned, faces) > 0
                && faces[0].confidence() >= FaceDetector.Face.CONFIDENCE_THRESHOLD;
    }

    private void finish(int result) {
        if (done) return;
        done = true;
        if (camera != null) camera.close();
        if (reader != null) reader.close();
        thread.quitSafely();
        new Handler(Looper.getMainLooper()).post(() -> callback.accept(result));
    }
}
