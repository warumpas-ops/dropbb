package com.dropbb.app;

import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

public class FontHelper {
    private static Typeface cachedFont;

    public static Typeface getFont(Context ctx) {
        if (cachedFont == null) {
            try {
                cachedFont = Typeface.createFromAsset(ctx.getAssets(), "fonts/SpaceGrotesk-Regular.ttf");
            } catch (Exception e) {
                cachedFont = Typeface.MONOSPACE;
            }
        }
        return cachedFont;
    }

    public static void apply(View root, Context ctx) {
        Typeface tf = getFont(ctx);
        if (root instanceof TextView) {
            ((TextView) root).setTypeface(tf);
        } else if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                apply(vg.getChildAt(i), ctx);
            }
        }
    }
}
