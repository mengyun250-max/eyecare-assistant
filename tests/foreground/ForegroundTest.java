package com.eyecare.app;
import java.util.*;
import java.lang.reflect.Field;

public class ForegroundTest {
    static long at(int day,int h,int m) {
        return new GregorianCalendar(2026,11,day,h,m).getTimeInMillis();
    }
    static WindowLedger.Win window(String pkg, int x,int y,int w,int h,boolean focus,boolean pip) {
        float wr=w/100f, hr=h/100f;
        boolean full=w==100 && h==100;
        boolean pane=WindowLedger.pane(full,wr,hr);
        return new WindowLedger.Win(pkg.hashCode(),1,1,0,focus,focus,pip,pkg,null,
            x,y,x+w,y+h,true,wr,hr,wr*hr,full,pane,!full&&!pane);
    }
    static Foreground.Snap show(WindowLedger.Win... windows) throws Exception {
        Field f=WindowLedger.class.getDeclaredField("wins");
        f.setAccessible(true);
        f.set(null,Arrays.asList(windows));
        return A11yEvents.publishCurrent();
    }
    public static void main(String[] args) throws Exception {
        Config c=new Config();
        c.quietOn=true;
        c.quietDays=1; // Monday
        long end=at(15,8,0);
        assert !Config.inQuiet(c,at(14,21,59));
        assert Config.inQuiet(c,at(14,22,0));
        assert Config.quietEndAt(c,at(15,7,59))==end;
        assert !Config.inQuiet(c,end);
        assert !Config.inQuiet(c,at(15,22,0));
        assert Config.nextReminder(c,at(14,21,59),1200)==end+1200000;
        assert Config.nextReminder(c,at(15,7,59),1200)==end+1200000;
        assert Config.reminderAt(c,end+1000,end+1200000,1200)==end+1200000;
        c.quietStart=c.quietEnd;
        assert !Config.inQuiet(c,at(14,8,0));
        c.quietStart=7*60;
        assert Config.inQuiet(c,at(14,7,0));
        c.whitelist.add("app.game");
        WindowLedger.Win main=window("app.main",0,0,100,100,false,false);
        Foreground.Snap s=show(main,window("app.game",10,15,30,30,true,false));
        assert s.pkg.equals("app.main") && Config.quietMatch(c,s)==2;
        assert !Config.fallbackAllowed(c,end,s);
        s=show(main,window("app.game",10,15,30,30,true,true));
        assert s.pip && Config.quietMatch(c,s)==0;
        assert !Config.fallbackAllowed(c,at(14,7,1),s);
        assert Config.fallbackAllowed(c,end,s);
        assert !Config.fallbackAllowed(c,end,null);
        s=show(window("app.game.clone",0,0,50,100,true,false),window("app.main",50,0,50,100,false,false));
        assert s.split && Config.quietMatch(c,s)==1;
        s=show(window("app.game",0,0,100,50,false,false),window("app.main",0,50,100,50,true,false));
        assert s.split && Config.quietMatch(c,s)==0;
        assert !show(window("a",0,0,100,55,true,false),window("b",0,30,100,55,false,false)).split;
        assert show()==null;
        assert !Foreground.plausiblePkg("vendor.home");
        assert !Config.inWhitelist(c,"app.gamepro");
        System.out.println("Quiet schedule, fallback and foreground cases passed");
    }
}
