package com.example.pictopdf;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.util.Log;

import androidx.exifinterface.media.ExifInterface;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

public class PdfMaker {

    public interface ProgressCallback {
        void onProgress(int done, int total); // done: 1..total
    }

    public static class Size {
        public final int w, h;
        public Size(int w, int h) { this.w = w; this.h = h; }
    }

    // 메인: 이미지들을 한 PDF로 (모든 페이지 동일 크기 = 최대 이미지 기준)
    public static void imagesToSinglePdf_MaxPage(
            Context context,
            List<Uri> imageUris,
            OutputStream out,
            Integer capMaxPx // 너무 큰 페이지 상한(원치 않으면 null)
    ) throws IOException {

        if (imageUris == null || imageUris.isEmpty()) {
            throw new IllegalArgumentException("imageUris is empty");
        }

        ContentResolver resolver = context.getContentResolver();

        // 1) 페이지 크기 = 최대 이미지 기준
        Size page = computePageSizeByMaxArea(resolver, imageUris);

        // 2) 너무 큰 페이지면 cap
        if (capMaxPx != null) {
            page = capPageSize(page, capMaxPx);
        }

        PdfDocument pdf = new PdfDocument();
        try {
            for (int i = 0; i < imageUris.size(); i++) {
                Uri uri = imageUris.get(i);

                PdfDocument.PageInfo pageInfo =
                        new PdfDocument.PageInfo.Builder(page.w, page.h, i + 1).create();
                PdfDocument.Page p = pdf.startPage(pageInfo);

                // 3) 페이지 크기에 맞춰 샘플링 디코딩(고해상도 유지 + OOM 방지)
                Bitmap bmp = decodeBitmapUpTo(resolver, uri, page.w, page.h);

                // 4) EXIF 회전 적용
                bmp = rotateBitmapIfNeeded(resolver, uri, bmp);

                // 5) 흰 배경 + fit-center로 그리기(여백 흰색)
                drawFitCenterWhite(p.getCanvas(), bmp, page.w, page.h);

                pdf.finishPage(p);
                bmp.recycle();
            }

            pdf.writeTo(out);
        } finally {
            pdf.close();
        }
    }

    public static void imagesToSinglePdf_MaxPage_WithOrientationPolicy(
            Context context,
            List<Uri> imageUris,
            OutputStream out,
            Integer capMaxPx,              // OOM 방지 상한(원치 않으면 null)
            boolean perImageOrientation,    // true면 "가로사진=가로페이지" 정책 적용
            ProgressCallback cb
    ) throws IOException {

        if (imageUris == null || imageUris.isEmpty()) {
            throw new IllegalArgumentException("imageUris is empty");
        }

        ContentResolver resolver = context.getContentResolver();

        // 1) 최대 이미지 기준 pagePortrait 계산
        Size portrait = computePageSizeByMaxArea(resolver, imageUris);

        if (capMaxPx != null) portrait = capPageSize(portrait, capMaxPx);

        // 2) 가로 템플릿(스왑)
        Size landscape = new Size(portrait.h, portrait.w);

        PdfDocument pdf = new PdfDocument();
        try {
            for (int i = 0; i < imageUris.size(); i++) {
                Uri uri = imageUris.get(i);

                // 이미지 표시 기준 w/h (EXIF 회전 반영)
                Size disp = readDisplaySize(resolver, uri);

                Size page = portrait;
                if (perImageOrientation) {
                    page = (disp.w >= disp.h) ? landscape : portrait;
                }

                PdfDocument.PageInfo pageInfo =
                        new PdfDocument.PageInfo.Builder(page.w, page.h, i + 1).create();
                PdfDocument.Page p = pdf.startPage(pageInfo);

                Bitmap bmp = decodeBitmapUpTo(resolver, uri, page.w, page.h);
                bmp = rotateBitmapIfNeeded(resolver, uri, bmp);
                drawFitCenterWhite(p.getCanvas(), bmp, page.w, page.h);

                pdf.finishPage(p);
                bmp.recycle();

                if (cb != null) cb.onProgress(i + 1, imageUris.size());
            }
            pdf.writeTo(out);
        } finally {
            pdf.close();
        }
    }

    // 페이지 크기 계산: "실제로 존재하는 한 장" 중 (w*h) 면적이 가장 큰 이미지의 display size(회전 반영)를 사용
    private static Size computePageSizeByMaxArea(ContentResolver resolver, List<Uri> uris) throws IOException {
        long bestArea = -1;
        int bestMaxEdge = -1; // (선택) 면적이 같을 때 더 큰 변을 우선
        Size best = new Size(1, 1);

        for (Uri u : uris) {
            Size s = readDisplaySize(resolver, u); // EXIF 회전 반영된 표시 크기
            long area = (long) s.w * (long) s.h;
            int maxEdge = Math.max(s.w, s.h);

            if (area > bestArea || (area == bestArea && maxEdge > bestMaxEdge)) {
                bestArea = area;
                bestMaxEdge = maxEdge;
                best = s;
            }
        }
        Log.d("PdfMaker", "base page = " + best.w + " x " + best.h + ", area=" + bestArea);
        return best; // 가장 큰 “한 장”의 크기
    }

    // 너무 큰 페이지를 capMaxPx 상한으로 캡 (비율 유지)
    private static Size capPageSize(Size page, int capMaxPx) {
        float scale = Math.min(
                capMaxPx / (float) page.w,
                capMaxPx / (float) page.h
        );
        scale = Math.min(scale, 1f); // 이미 작으면 그대로
        int w = Math.max(1, Math.round(page.w * scale));
        int h = Math.max(1, Math.round(page.h * scale));
        return new Size(w, h);
    }

    // bounds만 읽고 + EXIF 회전이면 w/h swap 해서 “표시 기준” 크기 반환
    private static Size readDisplaySize(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;

        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) throw new IOException("openInputStream failed: " + uri);
            BitmapFactory.decodeStream(is, null, opts);
        }

        int w = opts.outWidth;
        int h = opts.outHeight;
        if (w <= 0 || h <= 0) throw new IOException("Invalid image size: " + uri);

        int orientation = readExifOrientation(resolver, uri);
        boolean rotated90 = (orientation == ExifInterface.ORIENTATION_ROTATE_90
                || orientation == ExifInterface.ORIENTATION_ROTATE_270);

        if (rotated90) {
            int tmp = w; w = h; h = tmp;
        }
        return new Size(w, h);
    }

    // EXIF orientation 읽기
    private static int readExifOrientation(ContentResolver resolver, Uri uri) {
        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) return ExifInterface.ORIENTATION_UNDEFINED;
            ExifInterface exif = new ExifInterface(is);
            return exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
            );
        } catch (Exception e) {
            return ExifInterface.ORIENTATION_UNDEFINED;
        }
    }

    // 페이지 크기에 맞춰 “필요한 만큼만” 샘플링 디코딩
    private static Bitmap decodeBitmapUpTo(ContentResolver resolver, Uri uri, int targetW, int targetH) throws IOException {
        BitmapFactory.Options b = new BitmapFactory.Options();
        b.inJustDecodeBounds = true;

        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) throw new IOException("openInputStream failed: " + uri);
            BitmapFactory.decodeStream(is, null, b);
        }

        int srcW = b.outWidth, srcH = b.outHeight;
        if (srcW <= 0 || srcH <= 0) throw new IOException("Invalid decode bounds: " + uri);

        int inSample = calcInSampleSize(srcW, srcH, targetW, targetH);

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = false;
        o.inSampleSize = inSample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;

        try (InputStream is2 = resolver.openInputStream(uri)) {
            if (is2 == null) throw new IOException("openInputStream failed: " + uri);
            Bitmap bmp = BitmapFactory.decodeStream(is2, null, o);
            if (bmp == null) throw new IOException("Bitmap decode failed: " + uri);
            return bmp;
        }
    }

    // 샘플링 계산: target 대비 너무 큰 경우만 줄임(화질 유지 우선)
    private static int calcInSampleSize(int srcW, int srcH, int reqW, int reqH) {
        int inSample = 1;
        // req*2 기준으로만 줄여서 과도한 다운스케일 방지
        while (srcW / inSample > reqW * 2 && srcH / inSample > reqH * 2) {
            inSample *= 2;
        }
        return Math.max(1, inSample);
    }

    // EXIF 회전 적용 (필요 시만)
    private static Bitmap rotateBitmapIfNeeded(ContentResolver resolver, Uri uri, Bitmap bmp) {
        int orientation = readExifOrientation(resolver, uri);

        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:  m.postRotate(90f); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180f); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270f); break;
            default:
                return bmp;
        }

        Bitmap out = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        if (out != bmp) bmp.recycle();
        return out;
    }

    // 흰 배경 + 비율 유지 fit-center
    private static void drawFitCenterWhite(Canvas canvas, Bitmap bmp, int pageW, int pageH) {
        canvas.drawColor(Color.WHITE);

        float scale = Math.min(pageW / (float) bmp.getWidth(), pageH / (float) bmp.getHeight());
        float drawW = bmp.getWidth() * scale;
        float drawH = bmp.getHeight() * scale;

        float left = (pageW - drawW) / 2f;
        float top  = (pageH - drawH) / 2f;

        RectF dst = new RectF(left, top, left + drawW, top + drawH);
        canvas.drawBitmap(bmp, null, dst, null);
    }
}
