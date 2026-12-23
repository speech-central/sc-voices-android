// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.energycheck;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;

public final class CheckActivity extends Activity {
    private static final int INK = 0xff142b43, BLUE = 0xff164b9c, MUTED = 0xff415975;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Button start, wake, copy;
    private TextView status, report, help;
    private ProgressBar progress;
    private boolean pendingWake;
    private String last = "";

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private TextView text(LinearLayout page, String label, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(color);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(dp(3),1f);
        t.setPadding(0,dp(5),0,dp(6));
        page.addView(t,-1,-2);
        return t;
    }
    private Button action(LinearLayout page, String caption, int color) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setText(caption);
        b.setTextColor(Color.WHITE);
        b.setBackgroundTintList(ColorStateList.valueOf(color));
        b.setMinHeight(dp(58));
        page.addView(b,-1,-2);
        return b;
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if(saved!=null)pendingWake=saved.getBoolean("wake");
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xfff4f7fb);
        scroll.setOnApplyWindowInsetsListener((v,w) -> {
            Insets i=w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return w;
        });
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22),dp(20),dp(22),dp(30));
        scroll.addView(page);
        setContentView(scroll);
        WindowInsetsController bars=getWindow().getInsetsController();
        if(bars!=null)bars.setSystemBarsAppearance(
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        text(page,"SC KOKORO    /    1.0.3 RC2",13,BLUE,true);
        text(page,"Speech Central simulator",26,INK,true);
        text(page,"Finish setup in the preview first. This silent test makes one request at a time and simulates playback from a 30-second buffer. It measures timing. Battery use requires a separate test.",16,MUTED,false);
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable box=new GradientDrawable();
        box.setCornerRadius(dp(15));
        box.setColor(0xffe3ecfb);
        panel.setBackground(box);
        panel.setPadding(dp(16),dp(12),dp(16),dp(16));
        LinearLayout.LayoutParams margin=new LinearLayout.LayoutParams(-1,-2);
        margin.setMargins(0,dp(12),0,dp(12));
        page.addView(panel,margin);
        status=text(panel,"Ready",19,INK,true);
        help=text(panel,"",15,MUTED,false);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        panel.addView(progress,-1,dp(10));
        start=action(page,"Run buffer test",BLUE);
        start.setOnClickListener(v -> {
            if(SimulationService.running) {
                startService(new Intent(this,SimulationService.class).setAction("stop"));
            } else ask(false);
        });
        copy=action(page,"Copy results",0xff096357);
        copy.setOnClickListener(v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Buffer Lab",report.getText().toString()));
            Toast.makeText(this,"Results copied",Toast.LENGTH_SHORT).show();
        });
        wake=action(page,"Run optional wake test",0xff415975);
        wake.setOnClickListener(v -> ask(true));
        text(page,"Test report",18,INK,true);
        report=text(page,"",13,INK,false);
        report.setTypeface(Typeface.MONOSPACE);
        report.setTextIsSelectable(true);
    }
    @Override public void onSaveInstanceState(Bundle b) {
        b.putBoolean("wake",pendingWake);
        super.onSaveInstanceState(b);
    }
    private void ask(boolean testWake) {
        pendingWake=testWake;
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},1);
        } else launch();
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] results) {
        super.onRequestPermissionsResult(code,p,results);
        if(code==1)launch();
    }
    private void launch() {
        if(SimulationService.running)return;
        try {
            startForegroundService(new Intent(this,SimulationService.class).putExtra("wake",pendingWake));
        } catch(RuntimeException e) {
            Toast.makeText(this,"Cannot start test: "+e.getClass().getSimpleName(),Toast.LENGTH_LONG).show();
        }
    }
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            boolean run=SimulationService.running;
            String result=SimulationService.report;
            if(result==null) result=getSharedPreferences("buffer",0).getString("report","");
            if(!last.equals(result)){report.setText(result);last=result;}
            String state=SimulationService.state;
            status.setText(state!=null ? state : result.isEmpty() ? "Ready" : "Saved test report");
            progress.setMax(Math.max(1,SimulationService.total));
            progress.setProgress(SimulationService.done);
            progress.setVisibility(run?View.VISIBLE:View.GONE);
            keepScreenOn(run && SimulationService.needScreen);
            help.setText(run?SimulationService.help:
                "Keep the screen on until prompted, then press the power button once. Wait for the completion notification or allow about 2 minutes on the SM-X210. The wake test has separate instructions.");
            start.setText(run?"Stop test":"Run buffer test");
            wake.setVisibility(run?View.GONE:View.VISIBLE);
            copy.setVisibility(result.isEmpty()?View.GONE:View.VISIBLE);
            ui.postDelayed(this,run?250:500);
        }
    };
    private void keepScreenOn(boolean on) {
        int flag=WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if(((getWindow().getAttributes().flags & flag)!=0)==on)return;
        if(on)getWindow().addFlags(flag);else getWindow().clearFlags(flag);
    }
    @Override protected void onStart(){super.onStart();ui.post(tick);}
    @Override protected void onStop(){ui.removeCallbacks(tick);keepScreenOn(false);super.onStop();}
}
