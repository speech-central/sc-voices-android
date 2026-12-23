// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.energycheck;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.speech.tts.*;
import android.view.Display;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/** The client stays alive independently of the Activity and issues one WAV at a time. */
public final class SimulationService extends Service {
    private static final String ENGINE = "com.labsii.voices.preview", CHANNEL = "speech-check";
    private static final int LIVE=51, FINISHED=52;
    // Only the main looper reads/writes the client UI state.
    static boolean running, needScreen;
    static String state, help="", report;
    static int done,total;

    private final Handler main=new Handler(Looper.getMainLooper());
    private final StringBuilder log=new StringBuilder();
    private final AtomicLong firstAudio=new AtomicLong();
    private final Runnable timeout=() -> end("Timed out. Check engine setup and the last request.");
    private final Runnable limit=() -> end("Run time limit reached");
    private final BroadcastReceiver screen=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            if(!active)return;
            boolean on=Intent.ACTION_SCREEN_ON.equals(intent.getAction());
            if(on && lockedStage) woke=true;
            line("Screen "+(on?"ON":"OFF")+" +"+(now()-began)+"ms");
        }
    };
    private NotificationManager notifications;
    private PowerManager power;
    private PowerManager.WakeLock lock;
    private TextToSpeech tts;
    private Scenario plan;
    private boolean active, registered, lockedStage, woke, sawOff, offControl;
    private long began, sent, deadline, waitStart, darkSince;
    private volatile String request;
    private StringBuilder rows;
    private File file;
    private int low, normal, high, rejected, missing, wrongLow, actualRows;
    private boolean wakeLow, wakeHigh;
    private long expectedBytes;
    private static long now(){return SystemClock.elapsedRealtime();}
    @Override public IBinder onBind(Intent intent){return null;}
    private Notification notification(String message,boolean ongoing){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,CheckActivity.class),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
            .setContentTitle("SC Buffer Lab").setContentText(message)
            .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(ongoing)
            .setOnlyAlertOnce(true).setContentIntent(open).setAutoCancel(!ongoing);
        if(Build.VERSION.SDK_INT>=31)b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if(ongoing){
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,SimulationService.class).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null,"Stop",stop).build());
            b.setProgress(total,done,false);
        }
        return b.build();
    }
    private void announce(String title,String detail){
        state=title; help=detail;
        try{ notifications.notify(LIVE,notification(title,true)); }catch(RuntimeException ignored){}
    }
    private void line(String s){
        log.append(s).append('\n');
        report=log.toString();
        getSharedPreferences("buffer",0).edit().putString("report",report).apply();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null || "stop".equals(intent.getAction())){
            if(active)end("Stopped by user");else stopSelf();
            return START_NOT_STICKY;
        }
        if(active)return START_NOT_STICKY;
        active=running=needScreen=true;
        plan=new Scenario(intent.getBooleanExtra("wake",false));
        done=0; total=plan.count(); began=now();
        state="Connecting to Kokoro…";
        help="Leave the screen on until prompted.";
        try {
            notifications=getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL,"Test progress",NotificationManager.IMPORTANCE_LOW));
            notifications.cancel(FINISHED);
            int type=Build.VERSION.SDK_INT>=35?ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING:ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            startForeground(LIVE,notification(state,true),type);
            power=getSystemService(PowerManager.class);
            lock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"SCBufferLab:simulation");
            lock.setReferenceCounted(false);
            lock.acquire(11*60_000L);
            main.postDelayed(limit,10*60_000L);
            IntentFilter filter=new IntentFilter(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            if(Build.VERSION.SDK_INT>=33) registerReceiver(screen,filter,Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screen,filter);
            registered=true;
            line("SC Buffer Lab 2 • "+(plan.wakeTest?"wake":"buffer")+" • "+Build.MODEL+" Android "+Build.VERSION.RELEASE+" API "+Build.VERSION.SDK_INT);
            PackageInfo info;
            try { info=getPackageManager().getPackageInfo(ENGINE,0); }
            catch(PackageManager.NameNotFoundException e){end("Install SC Kokoro 1.0.3 RC2 first.");return START_NOT_STICKY;}
            if(info.getLongVersionCode()!=110 || !"1.0.3".equals(info.versionName)){
                end("Expected preview build 110. Found "+info.versionName+" / "+info.getLongVersionCode());
                return START_NOT_STICKY;
            }
            line(ENGINE+" 1.0.3 (110) • Heart 1× • "+powerState());
            line("ms • file to done / first client PCM if available • requested>applied • need=remaining prediction+reserve • pcmAt=from engine entry");
            line("Silent file synthesis. Virtual playback. No battery or clock measurements.");
            main.postDelayed(timeout,30_000);
            tts=new TextToSpeech(this,code -> main.post(() -> {
                if(!active)return;
                if(code!=TextToSpeech.SUCCESS){end("Cannot connect. Complete setup in the preview.");return;}
                connected();
            }), ENGINE);
        } catch(Exception e){end("Start failed: "+e.getClass().getSimpleName());}
        return START_NOT_STICKY;
    }
    private String powerState(){
        Display d=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        boolean keyguard=getSystemService(KeyguardManager.class).isKeyguardLocked();
        return "interactive="+power.isInteractive()+" keyguard="+keyguard+" display="+(d==null?"?":d.getState())+
            " saver="+power.isPowerSaveMode()+" th="+power.getCurrentThermalStatus();
    }
    private void connected(){
        try {
            Voice heart=null;
            for(Voice v:tts.getVoices())if("af_heart".equals(v.getName()) && Locale.US.equals(v.getLocale()))heart=v;
            if(heart==null || tts.setVoice(heart)!=TextToSpeech.SUCCESS || tts.setSpeechRate(1f)!=0 || tts.setPitch(1f)!=0){
                end("Heart unavailable. Complete setup in SC Kokoro 1.0.3 RC2.");return;
            }
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                @Override public void onStart(String id){}
                @Override public void onAudioAvailable(String id,byte[] bytes){
                    if(id.equals(request) && bytes.length>0)firstAudio.compareAndSet(0,now());
                }
                @Override public void onError(String id){onError(id,-1);}
                @Override public void onError(String id,int code){main.post(() -> {if(id.equals(request))end("Synthesis error "+code);});}
                @Override public void onStop(String id,boolean interrupted){main.post(() -> {if(id.equals(request))end("Engine stopped request");});}
                @Override public void onDone(String id){
                    long completed=now();
                    // The report and TTS completion use distinct Binder objects.
                    main.post(() -> {
                        if(!id.equals(request))return;
                        int count=Scenario.THREE.equals(plan.text())?3:1;
                        if(actualRows>=count)complete(completed);
                        else main.postDelayed(() -> {if(id.equals(request))complete(completed);},120);
                    });
                }
            });
            next();
        } catch(Exception e){end("Preview setup failed: "+e.getClass().getSimpleName());}
    }
    private void next(){
        if(!active)return;
        main.removeCallbacks(timeout);
        if(!lock.isHeld()){end("Wake lock expired");return;}
        done=plan.index;
        if(done==total){
            if(!plan.wakeTest)line("Virtual 1× reading • "+Scenario.STREAM+" requests • gaps="+plan.gaps+" gapMs="+plan.gapMs);
            line("Chunks HIGH="+high+" NORMAL="+normal+" LOW="+low+" fallback="+rejected+" missing="+missing+" invalidLOW="+wrongLow);
            if(!offControl)line("Screen-on control was not interactive.");
            if(!sawOff)line("No confirmed screen-off + keyguard. Check tablet lock-screen settings.");
            if(plan.wakeTest)line(wakeLow && wakeHigh && woke ?
                "Observed LOW then HIGH in the same request during wake." :
                "No confirmed LOW to HIGH transition within the request. Check timing and repeat.");
            if(!plan.wakeTest && woke)line("Screen woke. Inspect the affected decisions or repeat with the screen off.");
            if(low==0)line("No accepted LOW observed. See decision reasons.");
            end(wrongLow>0 || missing>0 || low==0 || !offControl || !sawOff || rejected>0 ||
                (plan.wakeTest ? !wakeLow || !wakeHigh || !woke : woke || plan.gaps>0) ? "Complete • review report" : "Complete");
            return;
        }
        if(done==Scenario.BEFORE_LOCK && !lockedStage){
            needScreen=false;
            announce("Lock the screen now",plan.wakeTest?
                "Press power once. Count five seconds, then wake the screen and leave it on until the test finishes.":
                "Press power once and keep the screen off. Wait for the notification, or allow about 2 minutes on the SM-X210.");
            waitStart=now();
            main.postDelayed(this::waitForLock,250);
            return;
        }
        if(done==Scenario.CONTROLS.length && plan.stream())line("Virtual buffer starts at 30000 ms; one file at a time.");
        if(done==1)offControl=power.isInteractive();
        announce((done+1)+" / "+total+"   "+plan.label(),!lockedStage ? "Keep the screen on. Wait for the lock prompt." :
            plan.wakeTest ? "Wake the tablet five seconds after locking. Leave it on." :
            "Keep the screen off. Opening the app will not stop the test.");
        issue();
    }
    private void waitForLock(){
        if(!active)return;
        long t=now();
        if(t-waitStart>120_000){end("No screen-off detected within two minutes");return;}
        if(power.isInteractive())darkSince=0;
        else {
            if(darkSince==0)darkSince=t;
            Display d=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            boolean locked=getSystemService(KeyguardManager.class).isKeyguardLocked();
            boolean off=d!=null && d.getState()==Display.STATE_OFF;
            if((locked && off && t-darkSince>=1500) || t-darkSince>=10_000){
                sawOff=locked && off;
                lockedStage=true;
                line("Locked phase +"+(t-began)+"ms "+powerState());
                next();return;
            }
        }
        main.postDelayed(this::waitForLock,250);
    }
    // Flatten the base framework receiver so the engine needs no client classes.
    private ResultReceiver receiver(String id){
        ResultReceiver callback=new ResultReceiver(main){
            @Override protected void onReceiveResult(int code,Bundle data){
                if(!id.equals(request) || data==null)return;
                String row=data.getString("row","");
                rows.append("\n  ").append(row);
                actualRows++;
                if(code==2){
                    low++;
                    if(deadline<=sent || !data.getBoolean("eligible") ||
                        data.getLong("left")<data.getLong("needed"))wrongLow++;
                }else if(code==1)normal++;
                else high++;
                if(code!=data.getInt("requested",code))rejected++;
                if(plan.wakeTest && done==2){
                    if(code==2)wakeLow=true;
                    else if(wakeLow && code==0 && !data.getBoolean("eligible"))wakeHigh=true;
                }
            }
        };
        Parcel parcel=Parcel.obtain();
        try{
            callback.writeToParcel(parcel,0);
            parcel.setDataPosition(0);
            return ResultReceiver.CREATOR.createFromParcel(parcel);
        }finally{parcel.recycle();}
    }
    private void issue(){
        try{
            request="sc-"+began+"-"+done;
            firstAudio.set(0);
            file=new File(getCacheDir(),"buffer-check.wav");
            if(file.exists() && !file.delete()){end("Cannot clear the previous WAV");return;}
            rows=new StringBuilder();
            actualRows=0;
            Bundle b=new Bundle();
            b.putParcelable(ENGINE+":preview-report",receiver(request));
            sent=now();
            deadline=plan.deadline(sent);
            if(deadline!=0)b.putLong(ENGINE+":buffer-until-ms",deadline);
            main.postDelayed(timeout,120_000);
            if(tts.synthesizeToFile(plan.text(),b,file,request)!=TextToSpeech.SUCCESS)end("TTS request rejected");
        }catch(Exception e){end("Dispatch failed: "+e.getClass().getSimpleName());}
    }
    private void complete(long completed){
        main.removeCallbacks(timeout);
        long bytes=file.length();
        if(bytes<=44 || ((bytes-44)&1)!=0){end("Invalid audio file ("+bytes+" B)");return;}
        // Android TTS writes 44-byte RIFF headers for the preview's mono PCM16 output.
        long audio=Math.round((bytes-44)*1000.0/48000.0);
        long first=firstAudio.get();
        boolean three=Scenario.THREE.equals(plan.text());
        if(!three && expectedBytes==0)expectedBytes=bytes;
        int expectedRows=three?3:1;
        if(actualRows<expectedRows)missing+=expectedRows-actualRows;
        String tick=""+(done+1)+" "+plan.label()+" budget="+(deadline==0?"none":deadline-sent)+
            " file="+(completed-sent)+" first="+(first==0?"-":first-sent)+" audio="+audio+
            (deadline>sent?" left="+(deadline-completed):"")+
            (!three && bytes!=expectedBytes?" size-change="+bytes:"")+
            (actualRows==0?" NO TRACE":"");
        plan.finish(completed,audio);
        request=null;
        file.delete();file=null;
        line(tick+rows);
        next();
    }
    private void end(String why){
        if(!active)return;
        active=false;
        request=null;
        main.removeCallbacksAndMessages(null);
        if(registered){unregisterReceiver(screen);registered=false;}
        if(tts!=null){
            try{tts.stop();tts.shutdown();}catch(RuntimeException ignored){}
            tts=null;
        }
        if(file!=null){file.delete();file=null;}
        if(lock!=null && lock.isHeld())lock.release();
        running=needScreen=false;
        state=why;
        line(why+" • "+((now()-began)/1000)+" s");
        stopForeground(STOP_FOREGROUND_REMOVE);
        try{notifications.notify(FINISHED,notification(why+" · Tap to copy results",false));}catch(RuntimeException ignored){}
        stopSelf();
    }
    @Override public void onTimeout(int startId,int fgsType){end("Android service time limit");}
    @Override public void onDestroy(){if(active)end("Service stopped • partial results");super.onDestroy();}
}
