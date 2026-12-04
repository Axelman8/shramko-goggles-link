package org.shramko.goggleslink.probe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.EnumMap;
import java.util.function.Consumer;

final class ProbeDashboard {
    enum Page {
        HOME("Goggles Link", ""),
        WIRELESS("Draadloos scherm", "Via DJI Wireless Streaming"),
        USB("Eyepiece via USB", "Kabelverbinding en USB-hosttest"),
        NETWORK("Eyepiece via netwerk", "Met een actieve ontvanger"),
        DIAGNOSIS("Diagnose", "Verbinding en video-encoder");

        final String title;
        final String description;

        Page(String title, String description) {
            this.title = title;
            this.description = description;
        }
    }

    private static final int BACKGROUND = 0xff0e171c;
    private static final int SURFACE = 0xff1e303b;
    private static final int OUTLINE = 0xff39515f;
    private static final int TEXT = 0xffeff5f6;
    private static final int SECONDARY = 0xffb5c9d3;
    private static final int ACCENT = 0xffcff97d;

    final LinearLayout root;
    final TextView sessionStatus;
    private final Context context;
    private final Button back;
    private final TextView title;
    private final ScrollView scroll;
    private final LinearLayout footer;
    private final EnumMap<Page, LinearLayout> pages = new EnumMap<>(Page.class);

    ProbeDashboard(Context context, Consumer<Page> openPage, Runnable stopCapture) {
        this.context = context;
        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BACKGROUND);

        back = button("‹ Overzicht", false, () -> openPage.accept(Page.HOME));
        LayoutParams backParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        backParams.setMargins(dp(20), dp(12), dp(20), 0);
        root.addView(back, backParams);
        title = label("", 28, TEXT);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setAccessibilityHeading(true);
        title.setPadding(dp(20), dp(14), dp(20), dp(14));
        root.addView(title);

        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setFocusableInTouchMode(true);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), 0, dp(20), dp(16));
        scroll.addView(content);
        root.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        for (Page page : Page.values()) {
            LinearLayout panel = new LinearLayout(context);
            panel.setOrientation(LinearLayout.VERTICAL);
            pages.put(page, panel);
            content.addView(panel);
        }
        addTileRow(Page.WIRELESS, Page.USB, openPage);
        addTileRow(Page.NETWORK, Page.DIAGNOSIS, openPage);

        footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(20), dp(10), dp(20), dp(12));
        footer.setBackgroundColor(0xff142229);
        sessionStatus = label("", 14, TEXT);
        sessionStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        footer.addView(sessionStatus);
        append(footer, button("Stop schermdeling", false, stopCapture));
        root.addView(footer);

        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            root.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            footer.setVisibility(insets.isVisible(WindowInsets.Type.ime()) ? View.GONE : View.VISIBLE);
            return insets;
        });
    }

    void show(Page selected) {
        back.setVisibility(selected == Page.HOME ? View.GONE : View.VISIBLE);
        title.setText(selected.title);
        root.setAccessibilityPaneTitle(selected.title);
        pages.forEach((page, panel) -> panel.setVisibility(page == selected ? View.VISIBLE : View.GONE));
        scroll.requestFocus();
        scroll.scrollTo(0, 0);
    }

    TextView addText(Page page, String text) {
        TextView view = label(text, 16, SECONDARY);
        append(pages.get(page), view);
        return view;
    }

    TextView addMetrics(Page page, String heading, String initialText) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setBackground(rounded(SURFACE, OUTLINE));
        TextView title = label(heading, 17, ACCENT);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setAccessibilityHeading(true);
        panel.addView(title);
        TextView metrics = label(initialText, 15, TEXT);
        metrics.setPadding(0, dp(8), 0, 0);
        metrics.setTextIsSelectable(true);
        // Do not announce a changing statistics block every second to screen readers.
        metrics.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        panel.addView(metrics);
        append(pages.get(page), panel);
        return metrics;
    }

    EditText addAddress(Page page, String fieldLabel, String hint) {
        EditText field = new EditText(context);
        field.setId(View.generateViewId());
        TextView label = label(fieldLabel, 15, TEXT);
        label.setLabelFor(field.getId());
        append(pages.get(page), label);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setTextSize(16);
        field.setTextColor(TEXT);
        field.setHintTextColor(SECONDARY);
        field.setHint(hint);
        field.setMinHeight(dp(52));
        field.setPadding(dp(12), dp(8), dp(12), dp(8));
        field.setBackground(surface(BACKGROUND));
        append(pages.get(page), field);
        return field;
    }

    void addAction(Page page, String text, boolean primary, Runnable action) {
        append(pages.get(page), button(text, primary, action));
    }

    private void addTileRow(Page left, Page right, Consumer<Page> openPage) {
        LinearLayout row = new LinearLayout(context);
        row.setBaselineAligned(false);
        row.addView(tile(left, openPage), new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        LayoutParams rightParams = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
        rightParams.setMarginStart(dp(10));
        row.addView(tile(right, openPage), rightParams);
        append(pages.get(Page.HOME), row);
    }

    private Button tile(Page page, Consumer<Page> openPage) {
        SpannableString text = new SpannableString(page.title + "\n" + page.description);
        int descriptionStart = page.title.length() + 1;
        text.setSpan(new StyleSpan(Typeface.BOLD), 0, page.title.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new RelativeSizeSpan(0.82f), descriptionStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(SECONDARY), descriptionStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        Button tile = button(text, false, () -> openPage.accept(page));
        tile.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        tile.setMinHeight(dp(112));
        tile.setPadding(dp(12), dp(12), dp(12), dp(12));
        return tile;
    }

    private Button button(CharSequence text, boolean primary, Runnable action) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(17);
        button.setTextColor(primary ? BACKGROUND : TEXT);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(52));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        int fill = primary ? ACCENT : SURFACE;
        int ripple = primary ? 0x30000000 : 0x24ffffff;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), surface(fill),
                rounded(Color.WHITE, Color.WHITE)));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(context);
        label.setText(text);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        label.setTextColor(color);
        return label;
    }

    private void append(LinearLayout panel, View child) {
        LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(10);
        panel.addView(child, params);
    }

    private StateListDrawable surface(int fill) {
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused},
                rounded(fill, fill == ACCENT ? BACKGROUND : ACCENT));
        background.addState(new int[0], rounded(fill, fill == ACCENT ? ACCENT : OUTLINE));
        return background;
    }

    private GradientDrawable rounded(int fill, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(12));
        shape.setStroke(dp(1), stroke);
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
