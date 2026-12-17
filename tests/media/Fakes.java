package com.eyecare.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

class Context {
    static final String AUDIO_SERVICE="audio", POWER_SERVICE="power", KEYGUARD_SERVICE="lock";
    static final int MODE_PRIVATE=0;
    final SharedPreferences prefs=new SharedPreferences();
    SharedPreferences getSharedPreferences(String key,int mode){return prefs;}
    String getPackageName(){return "guard";}
    Object getSystemService(String name){
        if(name.equals(AUDIO_SERVICE)) return new AudioManager();
        if(name.equals(POWER_SERVICE)) return new PowerManager();
        return new KeyguardManager();
    }
}
class SharedPreferences {
    volatile String raw="";
    String getString(String k,String fallback){return raw;}
    SharedPreferences edit(){return this;}
    SharedPreferences putString(String k,String v){raw=v;return this;}
    void apply(){}
}
class AudioManager {
    static int mode;
    int getMode(){return mode;}
    boolean isMusicActive(){
        for(MediaController c: MediaCtrl.all) if(c.audible) return true;
        return false;
    }
    void dispatchMediaKeyEvent(KeyEvent e){throw new AssertionError("unexpected key");}
}
class PowerManager { boolean isInteractive(){return true;} }
class KeyguardManager { boolean isKeyguardLocked(){return false;} }
class KeyEvent {
    static final int ACTION_DOWN=0,ACTION_UP=1,KEYCODE_MEDIA_PAUSE=127;
    KeyEvent(long a,long b,int c,int d,int e){}
}
class MediaMetadata {
    static final String METADATA_KEY_MEDIA_ID="id";
    String id="one";
    String getString(String key){return id;}
}
class PlaybackState {
    static final int ACTION_PAUSE=2,ACTION_PLAY=4,ACTION_PLAY_PAUSE=512,STATE_STOPPED=1,STATE_NONE=0,STATE_PAUSED=2,STATE_ERROR=7,STATE_CONNECTING=8;
    volatile int state;
    long updated=100, position=1234;
    int getState(){return state;}
    long getActions(){return 6;}
    long getPosition(){return position;}
    long getLastPositionUpdateTime(){return updated;}
}
class MediaController {
    final String pkg;
    final PlaybackState ps=new PlaybackState();
    final MediaMetadata metadata=new MediaMetadata();
    volatile boolean audible;
    int plays, pauses;
    Runnable onPause;
    MediaController(String p,int state){pkg=p; ps.state=state; audible=state==3;}
    String getPackageName(){return pkg;}
    Object getSessionToken(){return this;}
    MediaMetadata getMetadata(){return metadata;}
    PlaybackState getPlaybackState(){return ps;}
    MediaController getTransportControls(){return this;}
    void pause(){
        pauses++;
        audible=false;
        if(onPause!=null) onPause.run();
        else ps.state=2;
    }
    void play(){plays++;ps.state=3;audible=true;}
}
class MediaCtrl {
    static volatile List<MediaController> all=new ArrayList<>();
    static boolean canRead(Context c){return true;}
    static boolean systemPkg(String p){return false;}
    static List<MediaController> sessions(Context c){return new ArrayList<>(all);}
}
class Foreground {
    static String fromA11y(){return "video";}
    static String fromUsage(Context c){return null;}
}
class A11yService {
    static final int CLICK_ALREADY=2, CLICK_OK=1;
    static boolean hasPlayControl(String p){return false;}
    static boolean waitOwnWindowGone(String p,long ms){return true;}
    static String describeWindows(){return "";}
    static int clickPlayUnique(String p,BooleanSupplier ok){throw new AssertionError("unexpected click");}
}
class TelegramVideo {
    volatile boolean waited;
    static boolean supports(String p){return false;}
    void awaitGesture(){waited=true;}
}
class Handler {static Runnable pending; Handler(Looper l){} void postDelayed(Runnable task,long delay){pending=task;}}
class Looper {static Looper getMainLooper(){return null;}}
class SystemClock {
    static long elapsedRealtime(){return System.nanoTime()/1000000L;}
    static long uptimeMillis(){return elapsedRealtime();}
}
class Dbg {
    static void i(String tag,String msg){}
    static void w(String tag,String msg){System.err.println(msg);}
}
class Overlay {
    static boolean showing;
    static Overlay get(){return new Overlay();}
    boolean isShowing(){return showing;}
}
