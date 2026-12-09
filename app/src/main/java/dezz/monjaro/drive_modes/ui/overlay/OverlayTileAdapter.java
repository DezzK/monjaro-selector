/*
 * Copyright © 2026 Dezz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package dezz.monjaro.drive_modes.ui.overlay;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

import dezz.monjaro.drive_modes.R;
import dezz.monjaro.drive_modes.car.DriveModeCatalog;
import dezz.monjaro.drive_modes.ui.tile.ModeTileView;

/**
 * Mode tiles of the overlay strip.
 *
 * Highlight is driven by the active CODE: in carousel mode every copy of the
 * selected mode is highlighted, so when the user scrolls and one copy moves
 * off-screen the next copy entering the viewport is already lit. The selection
 * only changes via explicit tap or a programmatic show — never via scrolling.
 * While the car is still switching to the active mode, its tiles say so.
 */
public class OverlayTileAdapter extends RecyclerView.Adapter<OverlayTileAdapter.TileVh> {

    public interface OnTileClickListener {
        void onTileClick(int modeCode, int position);
    }

    public static final int NO_CODE = Integer.MIN_VALUE;

    private final List<Integer> codes = new ArrayList<>();
    private int activeCode = NO_CODE;
    private boolean switching;

    @Nullable
    private OnTileClickListener clickListener;

    public void setOnTileClickListener(@Nullable OnTileClickListener listener) {
        this.clickListener = listener;
    }

    public void setData(@NonNull List<Integer> newCodes, int activeCode, boolean switching) {
        codes.clear();
        codes.addAll(newCodes);
        this.activeCode = activeCode;
        this.switching = switching;
        notifyDataSetChanged();
    }

    /** Moves the highlight to {@code newCode}; {@code switching} while the car is not there yet. */
    public void setActive(int newCode, boolean switching) {
        if (newCode == activeCode && switching == this.switching) return;
        int prev = activeCode;
        activeCode = newCode;
        this.switching = switching;
        for (int i = 0; i < codes.size(); i++) {
            int c = codes.get(i);
            if (c == prev || c == newCode) notifyItemChanged(i);
        }
    }

    public int getActiveCode() {
        return activeCode;
    }

    @NonNull
    @Override
    public TileVh onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.overlay_mode_tile, parent, false);
        final TileVh holder = new TileVh(v);
        v.setOnClickListener(view -> {
            if (clickListener == null) return;
            int pos = holder.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= codes.size()) return;
            clickListener.onTileClick(codes.get(pos), pos);
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull TileVh h, int position) {
        int code = codes.get(position);
        h.tile.show(DriveModeCatalog.byCodeOrGeneric(code), code == activeCode, switching);
    }

    @Override
    public int getItemCount() {
        return codes.size();
    }

    static class TileVh extends RecyclerView.ViewHolder {
        final ModeTileView tile;

        TileVh(View v) {
            super(v);
            tile = (ModeTileView) v;
        }
    }
}
