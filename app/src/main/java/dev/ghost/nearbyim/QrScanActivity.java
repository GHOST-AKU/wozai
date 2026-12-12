package dev.ghost.nearbyim;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

/** Legacy presentation for the offline safety-code scanner. */
public final class QrScanActivity extends Activity implements QrCameraPreview.Listener {
    private FoldWindow.SafeArea foldArea;
    private QrCameraPreview preview;
    private TextView status;
    private TextView focusStatus;
    private Button refocus;
    private View focusIndicator;

    @Override protected void attachBaseContext(Context context) {
        super.attachBaseContext(AppAppearance.wrap(AppLanguage.wrap(context)));
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.BLACK);
        foldArea=new FoldWindow.SafeArea(this,root);root.setOnApplyWindowInsetsListener((v,insets)->foldArea.windowInsets(insets,0,0,0,0));
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);ImageButton back=new ImageButton(this);back.setImageResource(R.drawable.outline_arrow_back_24);back.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));back.setBackgroundColor(Color.TRANSPARENT);back.setContentDescription(text("close"));back.setOnClickListener(v->finish());toolbar.addView(back,new LinearLayout.LayoutParams(dp(48),dp(56)));
        TextView title=new TextView(this);title.setText(text("verificationScan"));title.setTextColor(Color.WHITE);title.setTextSize(20);toolbar.addView(title);root.addView(toolbar);
        FrameLayout holder = new FrameLayout(this);
        preview = new QrCameraPreview(this, text("verificationFocusHint"), this);
        holder.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        focusIndicator = new View(this);
        focusIndicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        focusIndicator.setVisibility(View.INVISIBLE);
        holder.addView(focusIndicator, new FrameLayout.LayoutParams(0, 0));
        root.addView(holder, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout focusControls=new LinearLayout(this);focusControls.setGravity(Gravity.CENTER_VERTICAL);focusControls.setPadding(dp(20),dp(12),dp(20),0);LinearLayout focusCopy=new LinearLayout(this);focusCopy.setOrientation(LinearLayout.VERTICAL);TextView focusHint=new TextView(this);focusHint.setTag("qrFocusHint");focusHint.setText(text("verificationFocusHint"));focusHint.setTextColor(Color.WHITE);focusHint.setTextSize(14);focusCopy.addView(focusHint);focusStatus=new TextView(this);focusStatus.setTag("qrFocusStatus");focusStatus.setVisibility(View.INVISIBLE);focusStatus.setTextColor(Color.WHITE);focusStatus.setTextSize(12);focusCopy.addView(focusStatus);focusControls.addView(focusCopy,new LinearLayout.LayoutParams(0,-2,1));
        refocus=new Button(this);refocus.setTag("qrRefocus");refocus.setText(text("verificationRefocus"));refocus.setTextSize(14);refocus.setEnabled(false);refocus.setMinHeight(dp(48));refocus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(48,60,71)));android.graphics.drawable.Drawable focusIcon=getDrawable(R.drawable.outline_refresh_24).mutate();focusIcon.setTint(Color.WHITE);refocus.setTextColor(Color.WHITE);refocus.setCompoundDrawablesRelativeWithIntrinsicBounds(focusIcon,null,null,null);refocus.setCompoundDrawablePadding(dp(6));refocus.setOnClickListener(v->preview.refocus());focusControls.addView(refocus);root.addView(focusControls);
        status=new TextView(this);status.setText(text("verificationExplain"));status.setTextSize(14);status.setTextColor(Color.WHITE);status.setPadding(dp(20),dp(16),dp(20),dp(24));root.addView(status);setContentView(root);
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.CAMERA},1);
    }

    @Override protected void onStart() { super.onStart(); foldArea.start(); }
    @Override protected void onStop() { foldArea.stop(); super.onStop(); }
    @Override protected void onResume() { super.onResume(); preview.start(); }
    @Override protected void onPause() { preview.stop(); super.onPause(); }
    @Override protected void onDestroy() { preview.close(); super.onDestroy(); }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != 1) return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) preview.retry();
        else status.setText(text("verificationCameraPermission"));
    }

    @Override public void decoded(String code) {
        setResult(RESULT_OK, new Intent().putExtra("code", code));
        finish();
    }

    @Override public void unavailable() { status.setText(text("verificationCameraUnavailable")); }

    @Override public void focusChanged(QrCameraFocus.State state, Rect indicator, boolean manual) {
        refocus.setEnabled(state!=QrCameraFocus.State.UNAVAILABLE);
        String key=state==QrCameraFocus.State.FOCUSING?"verificationFocusing":state==QrCameraFocus.State.FOCUSED?"verificationFocusLocked":state==QrCameraFocus.State.FAILED?"verificationFocusFailed":state==QrCameraFocus.State.UNAVAILABLE?"verificationFocusUnavailable":"verificationFocusHint";
        focusStatus.setAccessibilityLiveRegion(!manual?View.ACCESSIBILITY_LIVE_REGION_NONE:View.ACCESSIBILITY_LIVE_REGION_POLITE);focusStatus.setText(state==QrCameraFocus.State.IDLE?"":text(key));focusStatus.setVisibility(state==QrCameraFocus.State.IDLE?View.INVISIBLE:View.VISIBLE);
        if(indicator==null){focusIndicator.setVisibility(View.INVISIBLE);return;}
        int color=state==QrCameraFocus.State.FOCUSED?Color.rgb(116,224,140):state==QrCameraFocus.State.FAILED?Color.rgb(255,151,127):Color.WHITE;GradientDrawable border=new GradientDrawable();border.setColor(Color.TRANSPARENT);border.setCornerRadius(dp(6));border.setStroke(dp(2),color);focusIndicator.setBackground(border);
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(indicator.width(), indicator.height());
        placement.leftMargin = indicator.left;
        placement.topMargin = indicator.top;
        focusIndicator.setLayoutParams(placement);
        focusIndicator.setVisibility(View.VISIBLE);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String text(String key) { return AndroidText.get(this, key); }
}
