package com.example.pictopdf;

import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.snackbar.Snackbar;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Locale;

import android.os.Handler;
import android.os.Looper;

public class MainActivity extends AppCompatActivity
        implements ImageListAdapter.DragStartListener,
        SimpleItemTouchCallback.SwipeListener,
        ImageListAdapter.DeleteListener {
    // 어댑터에서 드래그 시작 요청 호출해서 드래그 연결, 터치콜백에서는 스와이프 감지만 하고 결과는 액티비티에 주게 ...

    private final ArrayList<Uri> selectedUris = new ArrayList<>(); // 선택 이미지 Uri 목록

    private RecyclerView rvImages; // 이미지 목록 보일 리사이클러뷰
    private ImageListAdapter adapter;
    private ItemTouchHelper itemTouchHelper;

    private ImageListAdapter.RemovedItem lastRemoved; // 최근 삭제 1건 Undo
    private Snackbar undoSnackbar;

    private ActivityResultLauncher<String[]> pickImagesLauncher; // 선택된 이미지 Uri 받을 목록
    private ActivityResultLauncher<String> createPdfLauncher; // 저장에 대한 Uri 받을 곳

    private View dot1, dot2, dot3;
    private boolean isConverting = false;
    private Handler mainHandler;

    private static final String KEY_SELECTED_URIS = "KEY_SELECTED_URIS";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        if (savedInstanceState != null) {
            ArrayList<String> uriStrings = savedInstanceState.getStringArrayList(KEY_SELECTED_URIS);
            if (uriStrings != null) {
                selectedUris.clear();
                for (String s : uriStrings) selectedUris.add(Uri.parse(s));
            }
        }

        findViewById(R.id.btnPick).setOnClickListener(v ->
                        pickImagesLauncher.launch(new String[]{"image/*"})
                // MIME 타입 필터 가능 = "image/*", "application/pdf" 등 필터 넓히면 모든 문서 선택 가능
                // 근데 지금 코드는 uri를 bitmap으로 디코딩해서 그리는 형태 코드라서 위에서 넓혀 버려도 제대로 저장 안될 거임
        );

        findViewById(R.id.btnSavePdf).setOnClickListener(v -> {
            if (selectedUris.isEmpty()) {
                Toast.makeText(this, "이미지를 먼저 선택하세요.", Toast.LENGTH_SHORT).show();
                return;
            }
            if (isConverting) {
                Toast.makeText(this, "변환 중입니다. 잠시만 기다려주세요.", Toast.LENGTH_SHORT).show();
                return;
            }
            createPdfLauncher.launch(buildDefaultPdfName());
        });

        rvImages = findViewById(R.id.rvImages);
        rvImages.setLayoutManager(new LinearLayoutManager(this)); // 세로 리스트 형태로 ...

        adapter = new ImageListAdapter(this, this, selectedUris, this);
        rvImages.setAdapter(adapter);

        itemTouchHelper = new ItemTouchHelper(new SimpleItemTouchCallback(adapter, this));
        itemTouchHelper.attachToRecyclerView(rvImages);

        mainHandler = new Handler(Looper.getMainLooper());

        dot1 = findViewById(R.id.dot1);
        dot2 = findViewById(R.id.dot2);
        dot3 = findViewById(R.id.dot3);
        setDots(0);

        // 이미지 다중 선택
        pickImagesLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenMultipleDocuments(),
                uris -> {
                    selectedUris.clear();

                    if (uris == null || uris.isEmpty()) {
                        adapter.notifyDataSetChanged();
                        return;
                    }

                    int dropped = 0;
                    for (Uri u : uris) {
                        String type = getContentResolver().getType(u); // image/jpeg, application/pdf 등으로 들어올 거임
                        if (type != null && type.startsWith("image/")) { // 근데 오로지 image만 가능하게 할 거임
                            selectedUris.add(u);
                        } else {
                            dropped++;
                        }
                    }

                    adapter.notifyDataSetChanged();

                    if (dropped > 0) {
                        // Snackbar를 띄울 기준 뷰: 화면 루트 또는 RecyclerView
                        View anchor = findViewById(android.R.id.content);
                        Snackbar.make(anchor,
                                        "이미지 파일만 지원합니다. " + dropped + "개 파일은 제외됨.",
                                        Snackbar.LENGTH_LONG)
                                .setAction("확인", v -> { /* no-op */ })
                                .show();
                    }
                }
        );

        // PDF 저장
        createPdfLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/pdf"),
                uri -> {
                    if (uri == null) return;

                    // UI: 변환 시작 상태
                    isConverting = true;
                    setButtonsEnabled(false);
                    setDots(0);

                    new Thread(() -> {
                        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                            if (out == null) throw new IOException("OutputStream is null");

                            PdfMaker.imagesToSinglePdfA4Fixed(
                                    this,
                                    selectedUris,
                                    out,
                                    (done, total) -> mainHandler.post(() -> updateDotsByProgress(done, total))
                            );

                            // 완료: 점 3개 모두 빨강 → Toast → 점 회색 리셋(URI 목록 유지)
                            mainHandler.post(() -> {
                                setDots(3);
                                Toast.makeText(this, "PDF 저장 완료", Toast.LENGTH_LONG).show();

                                mainHandler.postDelayed(() -> {
                                    setDots(0);
                                    setButtonsEnabled(true);
                                    isConverting = false;
                                }, 900);
                            });
                            out.flush(); // 이거 안해주면 표시될 때 0B로 뜨는 오류 (버퍼 확정 전에 파일 메타데이터가 먼저 조회됨)
                        } catch (Exception e) {
                            e.printStackTrace();
                            mainHandler.post(() -> {
                                Toast.makeText(this, "PDF 생성 실패: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                setDots(0);
                                setButtonsEnabled(true);
                                isConverting = false;
                            });
                        }
                    }).start();
                }
        );
    }

    @Override
    public void onStartDrag(RecyclerView.ViewHolder viewHolder) {
        itemTouchHelper.startDrag(viewHolder);
    }

    private String buildDefaultPdfName() {
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HH", Locale.KOREA));
        return ts + "_합본.pdf";
    }

    @Override
    public void onItemSwiped(int position) { // 스와이프 발생
        // 기존 스낵바가 있으면 정리
        if (undoSnackbar != null) undoSnackbar.dismiss();

        lastRemoved = adapter.removeAtForUndo(position);

        undoSnackbar = Snackbar.make(rvImages, "삭제됨", Snackbar.LENGTH_LONG)
                .setAction("삭제 취소", v -> {
                    adapter.restore(lastRemoved);
                    lastRemoved = null;
                });

        undoSnackbar.addCallback(new Snackbar.Callback() {
            @Override
            public void onDismissed(Snackbar transientBottomBar, int event) {
                // 여기서 “진짜 삭제 확정” 처리를 하고 싶으면(DB 저장 같은 ...) 이 위치에 두면 된다고 함.
                // 현재는 리스트 메모리만 관리하므로 별도 처리 필요하지 않음 !
            }
        });

        undoSnackbar.show();
    }

    private void setDots(int activeCount) {
        if (dot1 == null || dot2 == null || dot3 == null) return;
        dot1.setBackgroundResource(activeCount >= 1 ? R.drawable.dot_active : R.drawable.dot_inactive);
        dot2.setBackgroundResource(activeCount >= 2 ? R.drawable.dot_active : R.drawable.dot_inactive);
        dot3.setBackgroundResource(activeCount >= 3 ? R.drawable.dot_active : R.drawable.dot_inactive);
    }

    private void updateDotsByProgress(int done, int total) {
        if (total <= 0) { setDots(0); return; }
        double ratio = done / (double) total;

        int active = (int) Math.floor(ratio * 3.0); // 올림 대신 내림해야 속도 천천히 올라가게 가능함
        active = Math.max(1, Math.min(3, active));

        // done==total(= writeTo까지 끝난 진짜 완료)일 때만 3개 보장
        if (done >= total) active = 3;
        setDots(active);
    }

    private void setButtonsEnabled(boolean enabled) {
        View pick = findViewById(R.id.btnPick);
        View save = findViewById(R.id.btnSavePdf);
        if (pick != null) pick.setEnabled(enabled);
        if (save != null) save.setEnabled(enabled);
    }

    @Override
    public void onDeleteRequested(int position) {
        // 버튼 삭제도 스와이프 삭제와 동일한 Undo 흐름을 사용
        onItemSwiped(position);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);

        ArrayList<String> uriStrings = new ArrayList<>(selectedUris.size());
        for (Uri u : selectedUris) uriStrings.add(u.toString());

        outState.putStringArrayList(KEY_SELECTED_URIS, uriStrings);
    }
}

