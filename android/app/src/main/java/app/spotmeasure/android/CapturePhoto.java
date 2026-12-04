package app.spotmeasure.android;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

final class CapturePhoto {
    static Bitmap readCameraFrame(int width, int height) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(width * height * Integer.BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer);
        if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
            throw new IllegalStateException("Could not capture the camera frame");
        }
        IntBuffer pixels = buffer.asIntBuffer();
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int[] row = new int[width];
        // OpenGL stores bottom-first RGBA; Android Bitmap expects top-first ARGB.
        for (int y = 0; y < height; y++) {
            pixels.get(row);
            for (int x = 0; x < width; x++) row[x] = rgbaToArgb(row[x]);
            bitmap.setPixels(row, 0, width, 0, height - y - 1, width, 1);
        }
        return bitmap;
    }

    static int rgbaToArgb(int pixel) {
        return 0xff000000 | ((pixel & 0xff) << 16) | (pixel & 0xff00) | ((pixel >>> 16) & 0xff);
    }

    static void saveToPhotos(Context context, Bitmap bitmap) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, filename());
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        boolean scopedStorage = Build.VERSION.SDK_INT >= 29;
        if (scopedStorage) {
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Spot Measure");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
        }
        ContentResolver resolver = context.getContentResolver();
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Photos could not create an image");
        boolean saved = false;
        try {
            try (OutputStream output = resolver.openOutputStream(uri)) {
                writeJpeg(bitmap, output);
            }
            if (scopedStorage) {
                ContentValues complete = new ContentValues();
                complete.put(MediaStore.Images.Media.IS_PENDING, 0);
                if (resolver.update(uri, complete, null, null) == 0) {
                    throw new IOException("Photos could not publish the image");
                }
            }
            saved = true;
        } finally {
            if (!saved) resolver.delete(uri, null, null);
        }
    }

    static Intent shareIntent(Context context, Bitmap bitmap) throws IOException {
        File directory = SharedCaptureProvider.directory(context);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Could not create the share directory");
        }
        File[] files = directory.listFiles();
        if (files != null) {
            long cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
            for (File file : files) {
                if (file.lastModified() < cutoff) file.delete();
            }
        }
        File image = new File(directory, UUID.randomUUID() + ".jpg");
        boolean written = false;
        try {
            try (OutputStream output = new FileOutputStream(image)) {
                writeJpeg(bitmap, output);
            }
            written = true;
        } finally {
            if (!written) image.delete();
        }
        Uri uri = new Uri.Builder().scheme("content")
            .authority(context.getPackageName() + ".captures").appendPath(image.getName()).build();
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("image/jpeg");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newUri(context.getContentResolver(), "Spot Measure photo", uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return Intent.createChooser(send, "Share measurement photo");
    }

    private static String filename() {
        String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        return "Spot-Measure-" + timestamp + ".jpg";
    }

    private static void writeJpeg(Bitmap bitmap, OutputStream output) throws IOException {
        if (output == null || !bitmap.compress(Bitmap.CompressFormat.JPEG, 94, output)) {
            throw new IOException("Could not write image");
        }
    }
}
