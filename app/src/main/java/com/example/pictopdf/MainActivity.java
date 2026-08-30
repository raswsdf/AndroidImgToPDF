package com.example.pictopdf;

import android.app.Dialog;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.pdf.PdfRenderer;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.widget.ImageView;
import android.widget.Toast;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;
import com.bumptech.glide.Glide;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import android.os.Handler;
import android.os.Looper;

public class MainActivity extends AppCompatActivity
        implements ImageListAdapter.DragStartListener,
        ImageListAdapter.DeleteListener,
        ImageListAdapter.PreviewListener {

    private final ArrayList<Uri> selectedUris = new ArrayList<>(); // 선택 이미지 URI 목록
    // URI 기준 중복 방지
    private final HashSet<Uri> selectedUriSet = new HashSet<>();

    private RecyclerView rvImages; // 선택 이미지 목록
    private ImageListAdapter adapter;
    private ItemTouchHelper itemTouchHelper;

    private ImageListAdapter.RemovedItem lastRemoved; // 최근 삭제 1건 Undo 정보
    private Snackbar undoSnackbar;

    private ActivityResultLauncher<String[]> pickImagesLauncher; // 다중 이미지 선택 결과
    private ActivityResultLauncher<String> createPdfLauncher; // PDF 저장 위치 결과

    private View dot1, dot2, dot3;
    private MaterialButton savePdfButton;
    private Dialog previewDialog;
    private ImageView previewImageView;
    private Uri previewUri;
    private boolean isConverting = false;
    private boolean isWritingFile = false;
    private int writingDotStep = 0;
    private Handler mainHandler;
    private final Runnable writingDotsAnimator = new Runnable() {
        // PDF 파일 작성 중 점 표시 반복
        @Override
        public void run() {
            if (!isConverting || !isWritingFile || mainHandler == null) return;
            writingDotStep = writingDotStep % 3 + 1;
            setDots(writingDotStep);
            mainHandler.postDelayed(this, 450L);
        }
    };

    private PdfMaker.Settings pendingPdfSettings =
            PdfMaker.Settings.a4(PdfMaker.PageOrientation.AUTO, 300);

    private static final String KEY_SELECTED_URIS = "KEY_SELECTED_URIS";
    private static final String KEY_PAGE_WIDTH_MM = "KEY_PAGE_WIDTH_MM";
    private static final String KEY_PAGE_HEIGHT_MM = "KEY_PAGE_HEIGHT_MM";
    private static final String KEY_PAGE_DPI = "KEY_PAGE_DPI";
    private static final String KEY_PAGE_ORIENTATION = "KEY_PAGE_ORIENTATION";

    // 화면 구성과 선택, 저장 런처 초기화
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        savePdfButton = findViewById(R.id.btnSavePdf);

        // 회전/프로세스 복구 시 선택 리스트 복원
        if (savedInstanceState != null) {
            ArrayList<String> uriStrings = savedInstanceState.getStringArrayList(KEY_SELECTED_URIS);
            if (uriStrings != null) {
                selectedUris.clear();
                selectedUriSet.clear();
                for (String s : uriStrings) {
                    Uri u = Uri.parse(s);
                    selectedUris.add(u);
                    selectedUriSet.add(u);
                }
            }

            float widthMm = savedInstanceState.getFloat(KEY_PAGE_WIDTH_MM, 210f);
            float heightMm = savedInstanceState.getFloat(KEY_PAGE_HEIGHT_MM, 297f);
            int dpi = savedInstanceState.getInt(KEY_PAGE_DPI, 300);
            String orientationName = savedInstanceState.getString(
                    KEY_PAGE_ORIENTATION,
                    PdfMaker.PageOrientation.AUTO.name()
            );
            try {
                pendingPdfSettings = new PdfMaker.Settings(
                        widthMm,
                        heightMm,
                        dpi,
                        PdfMaker.PageOrientation.valueOf(orientationName)
                );
            } catch (IllegalArgumentException ignored) {
                pendingPdfSettings = PdfMaker.Settings.a4(PdfMaker.PageOrientation.AUTO, 300);
            }
        }

        findViewById(R.id.btnPick).setOnClickListener(v ->
                        pickImagesLauncher.launch(new String[]{"image/*"})
                // 비트맵 디코딩 가능한 이미지 MIME 한정
        );

        savePdfButton.setOnClickListener(v -> {
            if (selectedUris.isEmpty()) {
                Toast.makeText(this, "이미지를 먼저 선택하세요.", Toast.LENGTH_SHORT).show();
                return;
            }
            if (isConverting) {
                Toast.makeText(this, "변환 중입니다. 잠시만 기다려주세요.", Toast.LENGTH_SHORT).show();
                return;
            }
            showPdfSettingsDialog();
        });

        rvImages = findViewById(R.id.rvImages);
        rvImages.setLayoutManager(new LinearLayoutManager(this));

        adapter = new ImageListAdapter(selectedUris, this, this, this);
        rvImages.setAdapter(adapter);

        itemTouchHelper = new ItemTouchHelper(new SimpleItemTouchCallback(adapter));
        itemTouchHelper.attachToRecyclerView(rvImages);

        mainHandler = new Handler(Looper.getMainLooper());

        dot1 = findViewById(R.id.dot1);
        dot2 = findViewById(R.id.dot2);
        dot3 = findViewById(R.id.dot3);
        setDots(0);

        // 이미지 다중 선택 결과 처리
        pickImagesLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenMultipleDocuments(),
                uris -> {
                    if (uris == null || uris.isEmpty()) return;

                    int dropped = 0;
                    int duplicated = 0;

                    int start = selectedUris.size();

                    for (Uri u : uris) {
                        String type = getContentResolver().getType(u);
                        if (type == null || !type.startsWith("image/")) {
                            dropped++;
                            continue;
                        }

                        try {
                            getContentResolver().takePersistableUriPermission(
                                    u,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            );
                        } catch (SecurityException ignored) {

                        }

                        // 기존 URI 중복 제외
                        if (selectedUriSet.contains(u)) {
                            duplicated++;
                            continue;
                        }

                        selectedUris.add(u);
                        selectedUriSet.add(u);
                    }

                    int added = selectedUris.size() - start;
                    if (added > 0) {
                        // 신규 항목 범위만 목록 갱신
                        adapter.notifyItemRangeInserted(start, added);
                        // 마지막 신규 항목으로 자동 이동
                        int last = selectedUris.size() - 1;
                        rvImages.post(() -> rvImages.smoothScrollToPosition(last));
                    }

                    if (dropped > 0 || duplicated > 0) {
                        View anchor = findViewById(android.R.id.content);
                        String msg;
                        if (dropped > 0 && duplicated > 0) {
                            msg = "이미지 외 " + dropped + "개 제외, 중복 " + duplicated + "개 제외";
                        } else if (dropped > 0) {
                            msg = "이미지 파일만 지원합니다. " + dropped + "개 파일은 제외됨.";
                        } else {
                            msg = "이미 추가된 이미지 " + duplicated + "개는 제외됨.";
                        }
                        Snackbar.make(anchor, msg, Snackbar.LENGTH_LONG).show();
                    }
                }
        );

        // PDF 저장 위치 결과 처리
        createPdfLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/pdf"),
                uri -> {
                    if (uri == null) return;

                    if (selectedUris.isEmpty()) {
                        Toast.makeText(this, "이미지를 먼저 선택하세요.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (isConverting) {
                        Toast.makeText(this, "변환 중입니다. 잠시만 기다려주세요.", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    startPdfConversion(uri);
                }
        );
    }

    // PDF 저장 중 요청 차단을 포함한 드래그 시작
    @Override
    public void onStartDrag(RecyclerView.ViewHolder viewHolder) {
        if (isConverting) return;
        itemTouchHelper.startDrag(viewHolder);
    }

    // PDF 저장 중 요청 차단을 포함한 이미지 미리보기 시작
    @Override
    public void onPreviewRequested(Uri uri) {
        if (isConverting) return;
        showImagePreview(uri);
    }

    // 비율 유지 전체 화면 이미지 미리보기 구성
    private void showImagePreview(Uri uri) {
        Dialog dialog = new Dialog(this);
        dialog.setContentView(R.layout.dialog_image_preview);
        dialog.setCanceledOnTouchOutside(true);

        ImageView imageView = dialog.findViewById(R.id.ivPreview);
        View background = dialog.findViewById(R.id.previewBackground);
        background.setOnClickListener(v -> dialog.dismiss());

        previewDialog = dialog;
        previewImageView = imageView;
        previewUri = uri;
        loadPreviewImage();

        dialog.setOnDismissListener(ignored -> {
            Glide.with(getApplicationContext()).clear(imageView);
            if (previewDialog == dialog) {
                previewDialog = null;
                previewImageView = null;
                previewUri = null;
            }
        });

        dialog.show();
        configurePreviewWindow();
    }

    // 화면 크기 기반 선명도 유지 이미지 로딩
    private void loadPreviewImage() {
        if (previewImageView == null || previewUri == null) return;
        Glide.with(this)
                .load(previewUri)
                .fitCenter()
                .into(previewImageView);
    }

    // 30퍼센트 검정 배경의 전체 화면 창 설정
    private void configurePreviewWindow() {
        if (previewDialog == null) return;
        Window window = previewDialog.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.dimAmount = 0.3f;
        window.setAttributes(attributes);
        window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
        );
    }

    // Activity 유지 상태의 회전 후 미리보기 재맞춤
    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (previewDialog == null || !previewDialog.isShowing()) return;
        previewImageView.post(() -> {
            configurePreviewWindow();
            Glide.with(this).clear(previewImageView);
            loadPreviewImage();
        });
    }

    // 현재 이미지 목록 기반 PDF 설정 창 표시
    private void showPdfSettingsDialog() {
        new PdfSettingsDialog(
                this,
                selectedUris,
                settings -> {
                    pendingPdfSettings = settings;
                    createPdfLauncher.launch(buildDefaultPdfName());
                }
        ).show();
    }

    // 시간 기반 기본 PDF 파일명 생성
    private String buildDefaultPdfName() {
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HH", Locale.KOREA));
        return ts + "_합본.pdf";
    }

    // 전체 성공 조건의 임시 PDF 생성·검증·최종 반영
    private void startPdfConversion(Uri outputUri) {
        dismissPendingUndo();
        isConverting = true;
        isWritingFile = false;
        setButtonsEnabled(false);

        List<Uri> snapshot = new ArrayList<>(selectedUris);
        PdfMaker.Settings settingsSnapshot = pendingPdfSettings;
        showImageProgress(0, snapshot.size());

        new Thread(() -> {
            File temporaryPdf = null;
            boolean completed = false;
            String failureMessage = null;
            try {
                temporaryPdf = File.createTempFile("pictopdf-", ".pdf", getCacheDir());
                try (OutputStream temporaryOut = new FileOutputStream(temporaryPdf)) {

                    PdfMaker.imagesToSinglePdf(
                            this,
                            snapshot,
                            temporaryOut,
                            settingsSnapshot,
                            (stage, done, total) -> mainHandler.post(() -> {
                                if (stage == PdfMaker.ProgressStage.WRITING_FILE) {
                                    showFileWritingState();
                                } else {
                                    showImageProgress(done, total);
                                }
                            })
                    );

                    temporaryOut.flush();
                }
                validateGeneratedPdf(temporaryPdf, snapshot.size());
                copyPdfToDestination(temporaryPdf, outputUri);
                completed = true;
            } catch (PdfMaker.InsufficientMemoryException | OutOfMemoryError e) {
                failureMessage = getString(R.string.pdf_memory_insufficient);
            } catch (Exception e) {
                e.printStackTrace();
                failureMessage = getString(R.string.pdf_creation_failed, e.getMessage());
            } finally {
                deleteTemporaryPdf(temporaryPdf);
                if (!completed && !deleteFailedOutput(outputUri)) {
                    failureMessage = getString(
                            R.string.pdf_failed_output_cleanup,
                            failureMessage == null ? "" : failureMessage
                    );
                }
            }

            if (completed) {
                mainHandler.post(this::finishConversionSuccessfully);
            } else {
                String finalFailureMessage = failureMessage == null
                        ? getString(R.string.pdf_creation_failed, "Unknown error")
                        : failureMessage;
                mainHandler.post(() -> finishConversionWithError(finalFailureMessage));
            }
        }, "pdf-writer").start();
    }

    // 빈 파일과 페이지 수 불일치를 포함한 PDF 구조 검증
    private void validateGeneratedPdf(File pdfFile, int expectedPageCount) throws IOException {
        if (pdfFile == null || !pdfFile.isFile() || pdfFile.length() <= 0L) {
            throw new IOException("Generated PDF is empty");
        }
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(
                pdfFile,
                ParcelFileDescriptor.MODE_READ_ONLY
        ); PdfRenderer renderer = new PdfRenderer(descriptor)) {
            if (renderer.getPageCount() != expectedPageCount) {
                throw new IOException("Generated PDF page count mismatch");
            }
        }
    }

    // 검증 완료 PDF의 최종 위치 덮어쓰기
    private void copyPdfToDestination(File pdfFile, Uri outputUri) throws IOException {
        try (InputStream input = new FileInputStream(pdfFile);
             OutputStream output = getContentResolver().openOutputStream(outputUri, "w")) {
            if (output == null) throw new IOException("OutputStream is null");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            output.flush();
        }
    }

    // 저장 제공자 삭제 미지원 시 false 반환을 포함한 실패 문서 삭제
    private boolean deleteFailedOutput(Uri outputUri) {
        try {
            if (DocumentsContract.isDocumentUri(this, outputUri)) {
                return DocumentsContract.deleteDocument(getContentResolver(), outputUri);
            }
            return getContentResolver().delete(outputUri, null, null) > 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    // 존재하는 앱 캐시 임시 PDF 삭제
    private void deleteTemporaryPdf(File pdfFile) {
        if (pdfFile != null && pdfFile.exists()) {
            pdfFile.delete();
        }
    }

    // 이미지 처리 장수 기반 진행 문구와 점 표시 갱신
    private void showImageProgress(int done, int total) {
        int percent = total <= 0 ? 0 : Math.round(done * 100f / total);
        percent = Math.max(0, Math.min(100, percent));
        updateDotsByProgress(percent, 100);
        savePdfButton.setText(getString(
                R.string.pdf_image_processing_progress,
                done,
                total,
                percent
        ));
    }

    // 측정 불가 - PDF 생성 단계 표시
    private void showFileWritingState() {
        isWritingFile = true;
        writingDotStep = 0;
        mainHandler.removeCallbacks(writingDotsAnimator);
        mainHandler.post(writingDotsAnimator);
        savePdfButton.setText(R.string.pdf_writing_file);
    }

    // 최종 스트림 종료 이후 성공 상태 표시
    private void finishConversionSuccessfully() {
        stopWritingDotsAnimation();
        setDots(3);
        savePdfButton.setText(R.string.pdf_saved_progress);
        Toast.makeText(this, R.string.pdf_save_complete, Toast.LENGTH_LONG).show();

        mainHandler.postDelayed(() -> {
            resetConversionUi();
            isConverting = false;
        }, 900);
    }

    // 오류 안내와 편집 상태 복구
    private void finishConversionWithError(String message) {
        stopWritingDotsAnimation();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        resetConversionUi();
        isConverting = false;
    }

    // 저장 버튼, 점, 목록 편집 상태 초기화
    private void resetConversionUi() {
        stopWritingDotsAnimation();
        setDots(0);
        savePdfButton.setText(R.string.save_pdf);
        setButtonsEnabled(true);
    }

    // PDF 작성 단계 점 반복 중지
    private void stopWritingDotsAnimation() {
        isWritingFile = false;
        writingDotStep = 0;
        if (mainHandler != null) {
            mainHandler.removeCallbacks(writingDotsAnimator);
        }
    }

    // 저장 중 차단을 포함한 삭제와 단일 Undo
    private void removeImageWithUndo(int position) {
        if (isConverting) return;
        if (undoSnackbar != null) undoSnackbar.dismiss();

        lastRemoved = adapter.removeAtForUndo(position);
        if (lastRemoved != null) {
            selectedUriSet.remove(lastRemoved.uri);
        }

        undoSnackbar = Snackbar.make(rvImages, "삭제됨", Snackbar.LENGTH_LONG)
                .setAction("삭제 취소", v -> {
                    if (lastRemoved != null) {
                        int restoredPos = adapter.restore(lastRemoved);
                        selectedUriSet.add(lastRemoved.uri);

                        // 레이아웃 반영 후 복구 위치 이동
                        rvImages.post(() -> {
                            RecyclerView.LayoutManager lm = rvImages.getLayoutManager();
                            if (lm instanceof LinearLayoutManager && restoredPos != RecyclerView.NO_POSITION) {
                                ((LinearLayoutManager) lm).scrollToPositionWithOffset(restoredPos, 0);
                            } else if (restoredPos != RecyclerView.NO_POSITION) {
                                rvImages.smoothScrollToPosition(restoredPos);
                            }
                        });

                        lastRemoved = null;
                    }
                });

        undoSnackbar.show();
    }

    // 삭제 버튼 요청의 공통 Undo 경로 전달
    @Override
    public void onDeleteRequested(int position) {
        removeImageWithUndo(position);
    }

    // PDF 저장 전 미결 Undo 종료와 삭제 확정
    private void dismissPendingUndo() {
        if (undoSnackbar != null) {
            undoSnackbar.dismiss();
            undoSnackbar = null;
        }
        lastRemoved = null;
    }

    // 활성 개수 기반 점 배경 상태 적용
    private void setDots(int activeCount) {
        if (dot1 == null || dot2 == null || dot3 == null) return;
        dot1.setBackgroundResource(activeCount >= 1 ? R.drawable.dot_active : R.drawable.dot_inactive);
        dot2.setBackgroundResource(activeCount >= 2 ? R.drawable.dot_active : R.drawable.dot_inactive);
        dot3.setBackgroundResource(activeCount >= 3 ? R.drawable.dot_active : R.drawable.dot_inactive);
    }

    // 진행 비율의 3단계 점 개수 변환
    private void updateDotsByProgress(int done, int total) {
        if (total <= 0 || done <= 0) { setDots(0); return; }
        double ratio = done / (double) total;

        int active = (int) Math.floor(ratio * 3.0); // 단계의 조기 완료 표시 방지용 내림
        active = Math.max(1, Math.min(3, active));

        // 이미지 처리 비율 완료 시 3개 활성화
        if (done >= total) active = 3;
        setDots(active);
    }

    // 저장 중 전체 선택, 저장, 목록 편집 상태 일괄 전환
    private void setButtonsEnabled(boolean enabled) {
        View pick = findViewById(R.id.btnPick);
        if (pick != null) pick.setEnabled(enabled);
        if (savePdfButton != null) savePdfButton.setEnabled(enabled);
        if (adapter != null) adapter.setEditingEnabled(enabled);
        if (itemTouchHelper != null) {
            itemTouchHelper.attachToRecyclerView(enabled ? rvImages : null);
        }
    }

    // 선택 목록과 PDF 설정값의 인스턴스 상태 저장
    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);

        ArrayList<String> uriStrings = new ArrayList<>(selectedUris.size());
        for (Uri u : selectedUris) uriStrings.add(u.toString());

        outState.putStringArrayList(KEY_SELECTED_URIS, uriStrings);
        outState.putFloat(KEY_PAGE_WIDTH_MM, pendingPdfSettings.pageWidthMm);
        outState.putFloat(KEY_PAGE_HEIGHT_MM, pendingPdfSettings.pageHeightMm);
        outState.putInt(KEY_PAGE_DPI, pendingPdfSettings.dpi);
        outState.putString(KEY_PAGE_ORIENTATION, pendingPdfSettings.orientation.name());
    }
}
