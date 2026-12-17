package com.eyecare.app;

import java.util.*;
import java.util.concurrent.*;

public class GuardFlowTest {
    static final Context c=new Context();
    static void drain() throws Exception {
        java.lang.reflect.Field f=MediaGuard.class.getDeclaredField("io");
        f.setAccessible(true);
        ((ExecutorService)f.get(MediaGuard.get())).submit(()->{}).get(6,TimeUnit.SECONDS);
    }
    static MediaController playing(String pkg){return new MediaController(pkg,3);}
    static void start(MediaController... cs) throws Exception {
        MediaCtrl.all=Arrays.asList(cs);
        MediaGuard.snapshot(c);
        MediaGuard.begin(c,5);
        drain();
    }
    static void end() throws Exception {
        MediaGuard.endSync();
        drain();
        assert c.prefs.raw.isEmpty();
    }
    public static void main(String[] args) throws Exception {
        MediaController recovered=new MediaController("saved",2);
        MediaController stale=new MediaController("stale",2);
        MediaCtrl.all=Arrays.asList(recovered,stale);
        long now=System.currentTimeMillis();
        c.prefs.raw="saved|1234|100|"+now+"|1|0|0\nstale|1234|100|"+(now-25200000)+"|1|0|0";
        MediaGuard.recover(c);
        MediaGuard.recover(c);
        drain();
        assert recovered.plays==1 && stale.plays==0 && c.prefs.raw.isEmpty();
        assert MediaGuardCore.playLabel("播放") && MediaGuardCore.playLabel("Play");
        assert !MediaGuardCore.playLabel("Playlist") && !MediaGuardCore.playLabel("Play all");
        assert !MediaGuardCore.recoverable(new MediaGuardCore.Owned("x",1,100,now+1,1),now,500);
        assert !MediaGuardCore.recoverable(new MediaGuardCore.Owned("x",1,600,now,1),now,500);
        assert !MediaGuardCore.recoverable(new MediaGuardCore.Owned("x",1,100,now,1,1,true),now,500);
        assert MediaGuardCore.decode("x|1|2|3|4|9|0").isEmpty();
        MediaController old=new MediaController("video",2), a=playing("video"), b=playing("video"), music=playing("music");
        start(old,a,b,music);
        assert MediaGuard.ownedCount()==3 && old.pauses==0;
        end();
        assert a.plays==1 && b.plays==1 && old.plays==0 && music.plays==1;
        MediaGuard.endSync();
        assert a.plays==1;
        start(a);
        a.ps.updated++;
        end();
        assert a.plays==1;
        start(b);
        b.metadata.id="changed";
        end();
        assert b.plays==1;
        start(music);
        MediaController other=new MediaController("music",2);
        MediaCtrl.all=Arrays.asList(other);
        end();
        assert other.plays==0 && music.plays==1;
        MediaController u=playing("manual");
        start(u);
        Thread.sleep(10);
        UserInput.note("manual");
        for(int i=0;i<80;i++) UserInput.note("guard");
        end();
        assert u.plays==0;
        MediaController call=playing("call");
        AudioManager.mode=3;
        start(call);
        end();
        assert call.pauses==0;
        AudioManager.mode=0;
        start(call);
        AudioManager.mode=2;
        end();
        assert call.plays==0;
        AudioManager.mode=0;
        MediaController swapped=playing("swapped");
        swapped.onPause=()->{swapped.metadata.id="new-track"; swapped.ps.state=2;};
        start(swapped);
        end();
        assert swapped.plays==0;
        MediaController late=playing("late");
        late.onPause=()->new Thread(()->{
            try{Thread.sleep(130);} catch(InterruptedException e){throw new RuntimeException(e);}
            late.ps.state=2;
        }).start();
        start(late);
        end();
        assert late.plays==1;
        MediaController early=playing("early");
        early.onPause=()->{early.ps.state=2; MediaGuard.end();};
        start(early);
        assert early.plays==1;
        MediaController auto=playing("video");
        MediaCtrl.all=Arrays.asList(old,auto);
        MediaGuard.snapshot(c);
        auto.ps.state=2;
        auto.audible=false;
        MediaGuard.begin(c,5);
        drain();
        end();
        assert auto.plays==1 && old.plays==0;
        MediaController changing=playing("video"), background=playing("background");
        MediaCtrl.all=Arrays.asList(changing,background);
        MediaGuard.snapshot(c);
        changing.ps.state=2;
        changing.audible=false;
        MediaGuard.begin(c,5);
        drain();
        end();
        assert changing.plays==1 && background.plays==1;
        MediaController moved=playing("moved");
        start(moved);
        moved.ps.position+=5000;
        end();
        assert moved.plays==0;
        MediaController userStarted=playing("userstart");
        start(userStarted);
        userStarted.ps.state=3;
        end();
        assert userStarted.plays==0;
        TelegramVideo tg=new TelegramVideo();
        MediaController qq=playing("qqmusic"),read=playing("read");
        MediaCtrl.all=Arrays.asList(qq,read);
        MediaGuard.snapshot(c);
        MediaGuard.beginSessions(c,5,tg);
        drain();
        MediaGuard.end();
        drain();
        assert tg.waited && qq.plays==1 && read.plays==1;
        MediaController timed=playing("timed");
        start(timed);
        Overlay.showing=true;
        Handler.pending.run();
        drain();
        assert timed.plays==0 && MediaGuard.ownedCount()==1;
        Overlay.showing=false;
        Handler.pending.run();
        drain();
        assert timed.plays==1;
        System.out.println("GuardFlowTest passed");
    }
}
