package com.limelight.utils;

import android.content.Context;
import android.os.Build;
import android.view.Display;
import android.view.WindowManager;

/** The one display helper the stream engine needs (from Moonlight's UiHelper). */
public class UiHelper {
    public static Display getDisplay(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return context.getDisplay();
        } else {
            return ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
        }
    }
}
