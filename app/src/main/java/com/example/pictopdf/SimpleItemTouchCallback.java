package com.example.pictopdf;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

public class SimpleItemTouchCallback extends ItemTouchHelper.Callback {

    private final ImageListAdapter adapter;

    // 드래그 대상 어댑터 연결
    public SimpleItemTouchCallback(ImageListAdapter adapter) {
        this.adapter = adapter;
    }

    // 핸들 전용 드래그를 위한 길게 누르기 비활성화
    @Override public boolean isLongPressDragEnabled() { return false; }
    // 삭제 버튼 전용 동작을 위한 스와이프 비활성화
    @Override public boolean isItemViewSwipeEnabled() { return false; }

    // 상하 드래그만 허용하는 이동 플래그 제공
    @Override
    public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        int dragFlags = ItemTouchHelper.UP | ItemTouchHelper.DOWN;
        return makeMovementFlags(dragFlags, 0);
    }

    // 유효 위치 검증을 어댑터에 위임한 항목 이동
    @Override
    public boolean onMove(@NonNull RecyclerView recyclerView,
                          @NonNull RecyclerView.ViewHolder viewHolder,
                          @NonNull RecyclerView.ViewHolder target) {
        adapter.onItemMove(viewHolder.getBindingAdapterPosition(), target.getBindingAdapterPosition());
        return true;
    }

    // 스와이프 비활성화에 따른 처리 없음
    @Override
    public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
    }

    // 드래그 완료 후 선택 순번 갱신
    @Override
    public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        super.clearView(recyclerView, viewHolder);
        adapter.onDragFinishedRefreshPositions();
    }
}
