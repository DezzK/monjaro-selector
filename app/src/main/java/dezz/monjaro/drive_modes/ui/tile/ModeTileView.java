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

package dezz.monjaro.drive_modes.ui.tile;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.graphics.ColorUtils;

import dezz.monjaro.drive_modes.R;
import dezz.monjaro.drive_modes.car.DriveModeCatalog;
import dezz.monjaro.drive_modes.car.DriveModeDescriptor;
import dezz.monjaro.drive_modes.ui.icon.ModeIcon;
import dezz.monjaro.drive_modes.util.Colors;

/**
 * One drive mode as a tile: its icon over its name, on the overlay and in the
 * settings preview of it. The tile owns how a mode looks idle, selected, and
 * selected while the car is still switching to it.
 *
 * Selected: the tile fills with a tint of the mode's color, gets an outline of
 * it, a larger icon and a bold, brighter name. Switching: the tint is fainter,
 * the outline pulses and the tile says so. Idle icons keep their color, a
 * little dimmed: a driver glancing at the screen finds a mode by its color.
 *
 * No glow under the selected tile: the shadow of a see-through tile either
 * darkens its tint or leaves a lighter hole in it.
 */
public final class ModeTileView extends FrameLayout {

    /** A mode color closer than this to the card cannot outline a tile on it. */
    private static final double MIN_HIGHLIGHT_CONTRAST = 1.5;
    private static final float IDLE_ICON_ALPHA = 0.8f;
    /** Share of the selected tint a tile has while the car switches to its mode. */
    private static final float SWITCHING_FILL_SHARE = 0.4f;
    private static final long EMPHASIS_ANIM_MS = 130L;
    private static final long PULSE_HALF_PERIOD_MS = 450L;
    private static final float PULSE_MIN_ALPHA = 0.2f;
    private static final int LABEL_WEIGHT = 500;
    private static final int LABEL_WEIGHT_SELECTED = 700;
    /** Emphasis past which the name switches to its selected weight. */
    private static final float BOLD_FROM_EMPHASIS = 0.5f;
    /** Ripple strength, as the share of the name color. */
    private static final float RIPPLE_ALPHA = 0.12f;
    private static final float NO_EMPHASIS = -1f;

    private final ImageView icon;
    private final TextView label;
    private final TextView pendingCaption;
    private final View pendingRing;
    private final GradientDrawable fill = new GradientDrawable();
    private final GradientDrawable ring = new GradientDrawable();

    private final int iconPx;
    private final int iconSelectedPx;
    private final float labelPx;
    private final float labelSelectedPx;
    private final int strokePx;
    private final boolean showsPendingCaption;
    private final float fillAlpha;
    @ColorInt private final int labelColor;
    @ColorInt private final int labelColorSelected;
    private final Typeface labelTypeface;
    private final Typeface labelTypefaceSelected;

    private int boundCode = DriveModeCatalog.NO_MODE;
    @ColorInt private int highlight;
    private boolean switching;
    /** 0 = idle, 1 = selected; in between while animating. */
    private float emphasis = NO_EMPHASIS;
    private float emphasisTarget = NO_EMPHASIS;
    @Nullable private ValueAnimator emphasisAnim;
    @Nullable private ObjectAnimator pulse;

    public ModeTileView(@NonNull Context context) {
        this(context, null);
    }

    public ModeTileView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        LayoutInflater.from(context).inflate(R.layout.view_mode_tile, this, true);
        icon = findViewById(R.id.tile_icon);
        label = findViewById(R.id.tile_label);
        pendingCaption = findViewById(R.id.tile_pending_caption);
        pendingRing = findViewById(R.id.tile_pending_ring);

        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.ModeTileView);
        iconPx = a.getDimensionPixelSize(R.styleable.ModeTileView_tileIconSize, 0);
        iconSelectedPx = a.getDimensionPixelSize(R.styleable.ModeTileView_tileIconSizeSelected, iconPx);
        labelPx = a.getDimension(R.styleable.ModeTileView_tileLabelSize, 0f);
        labelSelectedPx = a.getDimension(R.styleable.ModeTileView_tileLabelSizeSelected, labelPx);
        float cornerPx = a.getDimension(R.styleable.ModeTileView_tileCornerRadius, 0f);
        showsPendingCaption = a.getBoolean(R.styleable.ModeTileView_tileShowsPendingCaption, false);
        a.recycle();

        strokePx = getResources().getDimensionPixelSize(R.dimen.tile_stroke);
        fillAlpha = ResourcesCompat.getFloat(getResources(), R.dimen.tile_fill_alpha);
        labelColor = ContextCompat.getColor(context, R.color.m3_on_surface_variant);
        labelColorSelected = ContextCompat.getColor(context, R.color.m3_on_surface);
        labelTypeface = Typeface.create(Typeface.DEFAULT, LABEL_WEIGHT, false);
        labelTypefaceSelected = Typeface.create(Typeface.DEFAULT, LABEL_WEIGHT_SELECTED, false);

        fill.setCornerRadius(cornerPx);
        ring.setCornerRadius(cornerPx);
        GradientDrawable rippleMask = new GradientDrawable();
        rippleMask.setCornerRadius(cornerPx);
        rippleMask.setColor(labelColorSelected);
        ColorStateList rippleColor = ColorStateList.valueOf(Colors.withAlpha(labelColorSelected, RIPPLE_ALPHA));
        setBackground(new RippleDrawable(rippleColor, fill, rippleMask));
        pendingRing.setBackground(ring);
        if (showsPendingCaption) pendingCaption.setVisibility(INVISIBLE);
    }

    /**
     * The color a mode is highlighted with: its own, unless that is too close
     * to the overlay card to show — then the text color of the theme.
     */
    @ColorInt
    public static int highlightColor(@NonNull Context ctx, @NonNull DriveModeDescriptor desc) {
        int accent = ContextCompat.getColor(ctx, desc.accentRes);
        int card = Colors.withAlpha(ContextCompat.getColor(ctx, R.color.overlay_card), 1f);
        return ColorUtils.calculateContrast(accent, card) >= MIN_HIGHLIGHT_CONTRAST
                ? accent
                : ContextCompat.getColor(ctx, R.color.m3_on_surface);
    }

    /**
     * Shows {@code desc} as idle, selected, or selected and still switching;
     * {@code switching} says whether the car is on its way to the selected
     * mode, so it matters only for the selected tile.
     * A tile that already shows this mode animates to the new state; one that
     * is (re)bound to another mode takes it at once.
     */
    public void show(@NonNull DriveModeDescriptor desc, boolean selected, boolean switching) {
        boolean sameMode = desc.code == boundCode;
        if (!sameMode) {
            boundCode = desc.code;
            highlight = highlightColor(getContext(), desc);
            ModeIcon.applyTo(icon, desc);
            label.setText(desc.labelRes);
            ring.setStroke(strokePx, highlight);
            pendingCaption.setTextColor(highlight);
        }
        this.switching = selected && switching;
        updatePulse();
        float target = selected ? 1f : 0f;
        boolean animating = emphasisAnim != null && emphasisAnim.isRunning();
        if (!sameMode || emphasis == NO_EMPHASIS || !isAttachedToWindow()) {
            if (animating) emphasisAnim.cancel();
            applyEmphasis(target);
        } else if (target != emphasisTarget) {
            animateEmphasis(target);
        } else if (!animating) {
            applyEmphasis(target);
        }
        // else: already heading to target; the next frame picks up `switching`.
        emphasisTarget = target;
    }

    private void animateEmphasis(float target) {
        if (emphasisAnim != null) emphasisAnim.cancel();
        emphasisAnim = ValueAnimator.ofFloat(emphasis, target);
        emphasisAnim.setDuration(EMPHASIS_ANIM_MS);
        emphasisAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        emphasisAnim.addUpdateListener(an -> applyEmphasis((float) an.getAnimatedValue()));
        emphasisAnim.start();
    }

    private void applyEmphasis(float e) {
        emphasis = e;
        int size = Math.round(lerp(iconPx, iconSelectedPx, e));
        ViewGroup.LayoutParams lp = icon.getLayoutParams();
        if (lp.width != size || lp.height != size) {
            lp.width = size;
            lp.height = size;
            icon.setLayoutParams(lp);
        }
        icon.setAlpha(lerp(IDLE_ICON_ALPHA, 1f, e));
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, lerp(labelPx, labelSelectedPx, e));
        label.setTextColor(ColorUtils.blendARGB(labelColor, labelColorSelected, e));
        label.setTypeface(e >= BOLD_FROM_EMPHASIS ? labelTypefaceSelected : labelTypeface);

        float tint = fillAlpha * e * (switching ? SWITCHING_FILL_SHARE : 1f);
        fill.setColor(Colors.withAlpha(highlight, tint));
        fill.setStroke(strokePx, Colors.withAlpha(highlight, switching ? 0f : e));
    }

    private void updatePulse() {
        if (showsPendingCaption) pendingCaption.setVisibility(switching ? VISIBLE : INVISIBLE);
        pendingRing.setVisibility(switching ? VISIBLE : GONE);
        if (switching && isAttachedToWindow()) {
            if (pulse == null) {
                pulse = ObjectAnimator.ofFloat(pendingRing, View.ALPHA, PULSE_MIN_ALPHA, 1f);
                pulse.setDuration(PULSE_HALF_PERIOD_MS);
                pulse.setRepeatMode(ValueAnimator.REVERSE);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
                pulse.start();
            }
        } else if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updatePulse();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (emphasisAnim != null) emphasisAnim.end();
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
        super.onDetachedFromWindow();
    }

    private static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }
}
