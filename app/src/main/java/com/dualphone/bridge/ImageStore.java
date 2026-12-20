package com.dualphone.bridge;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Menyimpan gambar yang diterima ke galeri (Pictures/DualPhoneBridge) dan membantu membagikannya. */
final class ImageStore {
    private ImageStore() { }

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US);

    static final class Saved {
        final Uri uri;
        final String mime;
        final String name;
        final Bitmap thumb;

        Saved(Uri uri, String mime, String name, Bitmap thumb) {
            this.uri = uri;
            this.mime = mime;
            this.name = name;
            this.thumb = thumb;
        }
    }

    /** Memvalidasi (magic bytes + dimensi) lalu menyimpan. Melempar IOException bila tidak valid. */
    static Saved save(Context ctx, byte[] data) throws IOException {
        String mime = Protocol.sniffMime(data);
        if (mime == null) {
            throw new IOException("Format gambar tidak didukung");
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384) {
            throw new IOException("Dimensi gambar tidak valid");
        }
        String ext = "image/png".equals(mime) ? ".png" : ("image/jpeg".equals(mime) ? ".jpg" : ".webp");
        String name = "DPB_" + STAMP.format(LocalDateTime.now()) + ext;

        ContentResolver cr = ctx.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Images.Media.MIME_TYPE, mime);
        v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DualPhoneBridge");
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (uri == null) {
            throw new IOException("Gagal membuat berkas di galeri");
        }
        try {
            try (OutputStream os = cr.openOutputStream(uri)) {
                if (os == null) {
                    throw new IOException("Gagal membuka berkas tujuan");
                }
                os.write(data);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(uri, done, null, null);
        } catch (IOException | RuntimeException e) {
            try {
                cr.delete(uri, null, null);
            } catch (RuntimeException ignored) {
                // Pembersihan best-effort.
            }
            throw e;
        }

        int max = Math.max(w, h);
        int sample = 1;
        while (max / sample > 1280) {
            sample *= 2;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap thumb = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        return new Saved(uri, mime, name, thumb);
    }

    /** Memuat pratinjau berukuran kecil dari URI galeri; null bila gagal. */
    static Bitmap loadThumb(Context ctx, Uri uri, int maxDim) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            try (InputStream is = cr.openInputStream(uri)) {
                if (is == null) {
                    return null;
                }
                BitmapFactory.decodeStream(is, null, b);
            }
            int max = Math.max(b.outWidth, b.outHeight);
            if (max <= 0) {
                return null;
            }
            int sample = 1;
            while (max / sample > maxDim) {
                sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            try (InputStream is2 = cr.openInputStream(uri)) {
                if (is2 == null) {
                    return null;
                }
                return BitmapFactory.decodeStream(is2, null, o);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static Intent buildShareChooser(Uri uri, String mime) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mime);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri("Screenshot", uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(send, "Kirim screenshot ke…");
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return chooser;
    }
}
