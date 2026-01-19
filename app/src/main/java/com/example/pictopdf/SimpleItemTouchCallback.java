package com.example.pictopdf;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

public class SimpleItemTouchCallback extends ItemTouchHelper.Callback {

    public interface SwipeListener {
        void onItemSwiped(int position);
    }

    private final ImageListAdapter adapter;
    private final SwipeListener swipeListener; // 0120 지금으로서는 쓸 일 X

    public SimpleItemTouchCallback(ImageListAdapter adapter, SwipeListener swipeListener) {
        this.adapter = adapter;
        this.swipeListener = swipeListener;
    }

    @Override public boolean isLongPressDragEnabled() { return false; }
    @Override public boolean isItemViewSwipeEnabled() { return true; }

    @Override
    public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        int dragFlags = ItemTouchHelper.UP | ItemTouchHelper.DOWN;
        int swipeFlags = 0; // 오히려 지금 불편해져서 삭제함. 나중에 쓸 거라면 해제만 하면 됨 !!!
        // = ItemTouchHelper.START | ItemTouchHelper.END;
        return makeMovementFlags(dragFlags, swipeFlags);
    }

    @Override
    public boolean onMove(@NonNull RecyclerView recyclerView,
                          @NonNull RecyclerView.ViewHolder viewHolder,
                          @NonNull RecyclerView.ViewHolder target) {
        adapter.onItemMove(viewHolder.getBindingAdapterPosition(), target.getBindingAdapterPosition());
        return true;
    }

    @Override
    public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
        // 0120 현재 호출될 일 없음!
//        int pos = viewHolder.getBindingAdapterPosition();
//        swipeListener.onItemSwiped(pos);
    }

    @Override
    public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        super.clearView(recyclerView, viewHolder);
        adapter.onDragFinishedRefreshPositions();
    }
}
