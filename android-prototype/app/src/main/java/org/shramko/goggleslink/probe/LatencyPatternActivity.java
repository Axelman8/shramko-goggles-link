package org.shramko.goggleslink.probe;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** A visual time reference; it does not calculate the goggles' display latency. */
public final class LatencyPatternActivity extends Activity {
    private static final String STARTED_AT = "startedAt";
    private static final int BACKGROUND = 0xff0e171c;
    private static final int TEXT = 0xffeff5f6;
    private static final int ACCENT = 0xffcff97d;
    private long startedAt;
    private PatternView pattern;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        startedAt = state == null ? SystemClock.elapsedRealtime()
                : state.getLong(STARTED_AT, SystemClock.elapsedRealtime());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            root.setPadding(safe.left + dp(16), safe.top + dp(8),
                    safe.right + dp(16), safe.bottom + dp(12));
            return insets;
        });

        Button back = new Button(this);
        back.setText("‹ Terug naar draadloos scherm");
        back.setAllCaps(false);
        back.setTextColor(TEXT);
        back.setTextSize(15);
        back.setBackgroundTintList(ColorStateList.valueOf(0xff1e303b));
        back.setOnClickListener(view -> finish());
        root.addView(back, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        pattern = new PatternView(this);
        root.addView(pattern, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        TextView instructions = new TextView(this);
        instructions.setTextColor(TEXT);
        instructions.setTextSize(14);
        instructions.setText("Film de telefoonteller en de teller in de bril tegelijk. Het verschil is een schatting van de beeldvertraging. Schermverversing en camera begrenzen de nauwkeurigheid.\nStart eerst schermdeling in Draadloos scherm; kies deze app of het hele scherm.");
        root.addView(instructions);
        setContentView(root);
        WindowInsetsController controls = getWindow().getInsetsController();
        if (controls != null) {
            controls.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controls.hide(WindowInsets.Type.systemBars());
        }
    }

    @Override protected void onResume() {
        super.onResume();
        pattern.start();
    }

    @Override protected void onPause() {
        pattern.stop();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(STARTED_AT, startedAt);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class PatternView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean animating;
        private final Runnable redraw = new Runnable() {
            @Override public void run() {
                if (!animating) return;
                invalidate();
                postOnAnimation(this);
            }
        };

        PatternView(Context context) {
            super(context);
            setContentDescription("Lopende teller voor visuele vergelijking met de bril. Tijd in seconden met milliseconden; bewegende groene balk.");
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void start() {
            if (animating) return;
            animating = true;
            postOnAnimation(redraw);
        }

        void stop() {
            animating = false;
            removeCallbacks(redraw);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            long elapsed = Math.max(0, SystemClock.elapsedRealtime() - startedAt);
            float width = getWidth();
            float height = getHeight();
            if (width <= 0 || height <= 0) return;

            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Typeface.DEFAULT);
            paint.setColor(TEXT);
            paint.setTextSize(Math.min(dp(20), height * 0.1f));
            canvas.drawText("MEETBEELD", width / 2f, height * 0.18f, paint);

            String timer = String.format(Locale.ROOT, "%03d.%03d", elapsed / 1000, elapsed % 1000);
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(Math.min(dp(130), height * 0.32f));
            float availableWidth = Math.max(1f, width - dp(16));
            float measuredWidth = paint.measureText(timer);
            if (measuredWidth > availableWidth) {
                paint.setTextSize(paint.getTextSize() * availableWidth / measuredWidth);
            }
            paint.setColor(ACCENT);
            canvas.drawText(timer, width / 2f, height * 0.53f, paint);

            paint.setTypeface(Typeface.DEFAULT);
            paint.setTextSize(Math.min(dp(17), height * 0.085f));
            paint.setColor(TEXT);
            canvas.drawText("seconden sinds openen", width / 2f, height * 0.67f, paint);

            float left = dp(8), right = width - dp(8);
            float trackHeight = Math.min(dp(18), height * 0.08f);
            float top = height * 0.79f;
            paint.setColor(0xff39515f);
            canvas.drawRoundRect(left, top, right, top + trackHeight, trackHeight / 2,
                    trackHeight / 2, paint);
            float markerWidth = Math.min(dp(42), (right - left) * 0.15f);
            float markerLeft = left + (right - left - markerWidth) * ((elapsed % 5000) / 5000f);
            paint.setColor(ACCENT);
            canvas.drawRoundRect(markerLeft, top, markerLeft + markerWidth, top + trackHeight,
                    trackHeight / 2, trackHeight / 2, paint);
        }
    }
}
