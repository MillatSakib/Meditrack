package com.example.meditrack.cloud;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.json.JSONArray;

/**
 * Compresses prescription images into Base64 for MongoDB Atlas cloud storage
 * and caches synced cloud images locally for smooth offline display.
 */
public final class ImageEncodingHelper {

    private static final int MAX_DIMENSION = 1024;
    private static final int MAX_BYTES = 450 * 1024;

    private ImageEncodingHelper() {
    }

    public static String encodeUriToBase64(Context context, Uri uri) {
        if (context == null || uri == null) return null;
        try {
            // 1. Read bounds only
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, boundsOpts);
            }

            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return null;
            }

            // 2. Calculate sample size
            int sampleSize = 1;
            int w = boundsOpts.outWidth;
            int h = boundsOpts.outHeight;
            while (w / sampleSize > MAX_DIMENSION * 2 || h / sampleSize > MAX_DIMENSION * 2) {
                sampleSize *= 2;
            }

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sampleSize;
            Bitmap bitmap;
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                bitmap = BitmapFactory.decodeStream(is, null, decodeOpts);
            }
            if (bitmap == null) return null;

            // 3. Scale to MAX_DIMENSION if still larger
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            if (bw > MAX_DIMENSION || bh > MAX_DIMENSION) {
                float ratio = Math.min((float) MAX_DIMENSION / bw, (float) MAX_DIMENSION / bh);
                int nw = Math.max(1, Math.round(bw * ratio));
                int nh = Math.max(1, Math.round(bh * ratio));
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true);
                if (scaled != bitmap) {
                    bitmap.recycle();
                }
                bitmap = scaled;
            }

            // 4. Compress JPEG within target size
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            int quality = 72;
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos);
            while (baos.size() > MAX_BYTES && quality > 30) {
                baos.reset();
                quality -= 15;
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos);
            }
            bitmap.recycle();

            return Base64Codec.encode(baos.toByteArray());
        } catch (Exception e) {
            return null;
        }
    }

    public static Bitmap decodeBase64ToBitmap(String base64) {
        if (base64 == null || base64.isEmpty()) return null;
        try {
            byte[] bytes = Base64Codec.decode(base64);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Writes Base64 JPEG data into app internal storage and returns its file URI string.
     */
    public static String cacheBase64ToLocalFile(Context context, String cloudId, String base64) {
        if (context == null || cloudId == null || base64 == null || base64.isEmpty()) {
            return null;
        }
        try {
            File dir = new File(context.getFilesDir(), "rx_images");
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            String safeName = cloudId.replaceAll("[^a-zA-Z0-9_-]", "_") + ".jpg";
            File outFile = new File(dir, safeName);
            byte[] bytes = Base64Codec.decode(base64);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(bytes);
            }
            return Uri.fromFile(outFile).toString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Encodes zero, one, or multiple image strings (URIs or Base64 payloads) into a backward-compatible
     * SQLite/MongoDB field value: empty string, plain single value, or JSON array for multiple items.
     */
    public static String serializeStringList(List<String> items) {
        if (items == null || items.isEmpty()) return "";
        List<String> clean = new ArrayList<>();
        for (String item : items) {
            if (item != null && !item.trim().isEmpty()) {
                clean.add(item.trim());
            }
        }
        if (clean.isEmpty()) return "";
        if (clean.size() == 1) return clean.get(0);
        JSONArray arr = new JSONArray();
        for (String item : clean) {
            arr.put(item);
        }
        return arr.toString();
    }

    /**
     * Decodes a persisted field written by {@link #serializeStringList(List)} or legacy single-value strings.
     */
    public static List<String> deserializeStringList(String raw) {
        if (raw == null) return Collections.emptyList();
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();
        if (trimmed.startsWith("[")) {
            try {
                JSONArray arr = new JSONArray(trimmed);
                List<String> out = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) out.add(s);
                }
                return out;
            } catch (Exception ignored) {
            }
        }
        return Collections.singletonList(trimmed);
    }

    public static String cacheIdForIndex(String cloudId, int index, int totalCount) {
        String safeCloudId = (cloudId != null && !cloudId.trim().isEmpty()) ? cloudId.trim() : "img";
        return totalCount <= 1 ? "ai_" + safeCloudId : "ai_" + safeCloudId + "_" + index;
    }
}
