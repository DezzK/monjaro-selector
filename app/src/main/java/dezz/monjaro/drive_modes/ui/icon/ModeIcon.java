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

package dezz.monjaro.drive_modes.ui.icon;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.chip.Chip;

import dezz.monjaro.drive_modes.car.DriveModeDescriptor;

/**
 * How a drive-mode icon looks wherever it is shown: the mode's vector with a
 * soft shadow, tinted with the mode's color. OEM icons are already filled with
 * that color, so the tint keeps them as they are.
 */
public final class ModeIcon {

    private ModeIcon() {}

    public static void applyTo(@NonNull ImageView view, @NonNull DriveModeDescriptor desc) {
        Context ctx = view.getContext();
        view.setImageDrawable(drawable(ctx, desc));
        view.setImageTintList(tint(ctx, desc));
    }

    public static void applyTo(@NonNull Chip chip, @NonNull DriveModeDescriptor desc) {
        Context ctx = chip.getContext();
        chip.setChipIcon(drawable(ctx, desc));
        chip.setChipIconTint(tint(ctx, desc));
    }

    @Nullable
    private static Drawable drawable(@NonNull Context ctx, @NonNull DriveModeDescriptor desc) {
        Drawable raw = ContextCompat.getDrawable(ctx, desc.iconRes);
        return raw != null ? new ShadowDrawable(raw) : null;
    }

    @NonNull
    private static ColorStateList tint(@NonNull Context ctx, @NonNull DriveModeDescriptor desc) {
        return ColorStateList.valueOf(ContextCompat.getColor(ctx, desc.accentRes));
    }
}
