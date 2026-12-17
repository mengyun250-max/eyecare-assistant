package com.eyecare.app;

/* JADX INFO: loaded from: classes.dex */
public class ReminderService extends android.app.Service {
    static final java.lang.String ACTION_BREAK_NOW = "com.eyecare.app.BREAK_NOW";
    static final java.lang.String ACTION_INT_DOWN = "com.eyecare.app.INT_DOWN";
    static final java.lang.String ACTION_INT_UP = "com.eyecare.app.INT_UP";
    static final java.lang.String ACTION_START = "com.eyecare.app.START";
    static final java.lang.String ACTION_STOP = "com.eyecare.app.STOP";
    static final java.lang.String ACTION_END_BREAK = "com.eyecare.app.END_BREAK";
    static final java.lang.String ACTION_TICK = "com.eyecare.app.TICK";
    static final int BK_MAX = 3600;
    static final int BK_MIN = 5;
    static final java.lang.String CH = "eyecare_v4";
    static final java.lang.String CH_STATE = "eyecare_v5";
    static final int DEF_BREAK = 20;
    static final int DEF_INTERVAL = 1200;
    static final int INT_MAX = 86400;
    static final int INT_MIN = 10;
    static final int NOTI_ID = 2401;
    private static final java.lang.String TAG = "eyecare-svc";
    private static volatile boolean running;
    private boolean a11yPrompted;
    private long lastA11yCheck;
    private boolean loopPosted;
    private boolean ticking;
    private Runnable pendingCheck;
    private TelegramVideo telegram;

    private void finishTelegram() {
        TelegramVideo t = telegram;
        telegram = null;
        if (t != null) t.finish();
    }
    /** 服务实例的第一条命令：只有冷启动才允许判断“跳过补休息” */
    private boolean firstCommand = true;
    static final int[] NOTI_ID_OLD = {2201};
    private static final java.lang.String[] CH_OLD = {"eyecare", "eyecare_v2", "eyecare_v3"};
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.lang.Runnable loop = new java.lang.Runnable() { // from class: com.eyecare.app.ReminderService.1
        @Override // java.lang.Runnable
        public void run() {
            com.eyecare.app.ReminderService.this.loopPosted = false;
            if (com.eyecare.app.Overlay.get().isShowing()) {
                return;
            }
            com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(com.eyecare.app.ReminderService.this, null);
            if (!configLoad.enabled) {
                com.eyecare.app.ReminderService.this.stopSelf();
                return;
            }
            long jCurrentTimeMillis = java.lang.System.currentTimeMillis();
            com.eyecare.app.History.maybeClean(com.eyecare.app.ReminderService.this);
            com.eyecare.app.History.trackQuiet(com.eyecare.app.ReminderService.this, configLoad, jCurrentTimeMillis);
            try {
                com.eyecare.app.usage.UsageEngine.syncArchiveAsync(com.eyecare.app.ReminderService.this);
            } catch (java.lang.Throwable ignored) { }
            try {
                com.eyecare.app.EyecareWidget.refreshIfDue(com.eyecare.app.ReminderService.this);
            } catch (java.lang.Throwable ignored) { }
            com.eyecare.app.ReminderService.this.keepA11yAlive(jCurrentTimeMillis);
            long j = configLoad.nextAt;
            if (j <= 0) {
                com.eyecare.app.ReminderService.this.scheduleNext(false);
            } else if (jCurrentTimeMillis >= j) {
                com.eyecare.app.ReminderService.this.tickNow(false);
                if (!ticking && pendingCheck == null && Config.load(ReminderService.this, null).nextAt <= j) {
                    com.eyecare.app.ReminderService reminderService = com.eyecare.app.ReminderService.this;
                    reminderService.markTicked(com.eyecare.app.Config.load(reminderService, null));
                }
            }
            long j2 = com.eyecare.app.Config.load(com.eyecare.app.ReminderService.this, null).nextAt;
            if ((j2 > 0 || !com.eyecare.app.Overlay.get().isShowing()) && !com.eyecare.app.ReminderService.this.loopPosted) {
                com.eyecare.app.ReminderService.this.loopPosted = true;
                com.eyecare.app.ReminderService.this.h.postDelayed(com.eyecare.app.ReminderService.this.loop,
                        com.eyecare.app.ReminderService.this.loopDelayMs(j2));
            }
        }
    };

    private final java.lang.Runnable notiRefresh = new java.lang.Runnable() { // from class: com.eyecare.app.ReminderService.3
        @Override // java.lang.Runnable
        public void run() {
            try {
                com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(com.eyecare.app.ReminderService.this, null);
                android.app.NotificationManager notificationManager = (android.app.NotificationManager) com.eyecare.app.ReminderService.this.getSystemService("notification");
                if (notificationManager != null) {
                    notificationManager.notify(com.eyecare.app.ReminderService.NOTI_ID, com.eyecare.app.ReminderService.this.buildNoti(configLoad));
                }
            } catch (java.lang.Throwable th) {
                android.util.Log.w(com.eyecare.app.ReminderService.TAG, "noti refresh", th);
            }
        }
    };

    static int stepFor(int i) {
        if (i < 60) {
            return 1;
        }
        if (i < BK_MAX) {
            return 60;
        }
        return BK_MAX;
    }

    @Override // android.app.Service
    public android.os.IBinder onBind(android.content.Intent intent) {
        return null;
    }

    static java.lang.String stepLabel(int i) {
        int iDurTier = com.eyecare.app.Util.durTier(i);
        if (iDurTier == 0) {
            return "1 秒";
        }
        return iDurTier == 1 ? "1 分" : "1 时";
    }

    static void start(android.content.Context context) {
        startWithAction(context, ACTION_START);
    }

    static void ensureRunning(android.content.Context context) {
        try {
            if (running) return;
            com.eyecare.app.Config cfg = com.eyecare.app.Config.load(context, null);
            if (!cfg.enabled) return;
            android.util.Log.i(TAG, "ensureRunning from bound service");
            startWithAction(context, ACTION_START);
            // 若 FGS 后台启动被拦，恢复闹钟仍能作为下一次拉起兜底；服务真启动后 onStartCommand 会取消它。
            try { com.eyecare.app.Scheduler.scheduleRecovery(context); } catch (java.lang.Throwable ignored) { }
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "ensureRunning", th);
        }
    }

    static void startWithAction(android.content.Context context, java.lang.String str) {
        try {
            context.startForegroundService(new android.content.Intent(context, (java.lang.Class<?>) com.eyecare.app.ReminderService.class).setAction(str));
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "start blocked: " + th.getClass().getSimpleName());
            if (ACTION_STOP.equals(str)) {
                return;
            }
            remindWithoutService(context);
        }
    }

    static void remindWithoutService(android.content.Context context) {
        try {
            com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(context, null);
            long jCurrentTimeMillis = java.lang.System.currentTimeMillis();
            if (configLoad.enabled && !Overlay.get().isShowing()) {
                if (configLoad.nextAt > jCurrentTimeMillis) {
                    Scheduler.schedule(context, configLoad.nextAt);
                    return;
                }
                long j2 = Config.nextReminder(configLoad, jCurrentTimeMillis, configLoad.interval);
                Settings.put(context, "lastTick", jCurrentTimeMillis, "nextAt", j2);
                Scheduler.schedule(context, j2);
                if (Config.inQuiet(configLoad, jCurrentTimeMillis)
                        || ScreenState.skipReason(context) != null) return;
                Foreground.Snap current = Foreground.resolveSnap(context, configLoad.fgSource);
                if (!Config.fallbackAllowed(configLoad, jCurrentTimeMillis, current)) return;
                Foreground.Snap usage = Foreground.usageSnap(context);
                if (Config.quietMatch(configLoad, usage) != 0) return;
                if (current.src != Foreground.Src.USAGE_RESUMED
                        && jCurrentTimeMillis - current.at > 2500L
                        && (usage == null || !current.pkg.equals(usage.pkg))) return;
                ensureChannel(context);
                android.app.NotificationManager notificationManager = (android.app.NotificationManager) context.getSystemService("notification");
                long j = context.getSharedPreferences("eyecare", 0).getLong("fallbackNotiAt", 0L);
                if (notificationManager != null && jCurrentTimeMillis - j > 60000) {
                    android.app.PendingIntent activity = android.app.PendingIntent.getActivity(context, 21, new android.content.Intent(context, (java.lang.Class<?>) com.eyecare.app.MainActivity.class).addFlags(268435456), 201326592);
                    android.app.Notification.Builder builder = new android.app.Notification.Builder(context, CH);
                    builder.setSmallIcon(com.eyecare.app.R.drawable.ic_timer).setContentTitle(configLoad.title).setContentText("远眺 6 米，放松眼睛 · 点此打开").setContentIntent(activity).setAutoCancel(true).setOnlyAlertOnce(true);
                    notificationManager.notify(2406, builder.build());
                    context.getSharedPreferences("eyecare", 0).edit().putLong("fallbackNotiAt", jCurrentTimeMillis).apply();
                }
            }
        } catch (java.lang.Throwable unused) {
        }
    }

    static void stop(android.content.Context context) {
        context.stopService(new android.content.Intent(context, (java.lang.Class<?>) com.eyecare.app.ReminderService.class));
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void keepA11yAlive(long j) {
        if (j - this.lastA11yCheck < 30000) {
            return;
        }
        this.lastA11yCheck = j;
        android.content.Context applicationContext = getApplicationContext();
        if (com.eyecare.app.Permissions.hasA11y(applicationContext) && com.eyecare.app.A11yService.isAlive()) {
            this.a11yPrompted = false;
            return;
        }
        if (com.eyecare.app.A11yKeeper.hasPerm(applicationContext) && com.eyecare.app.A11yKeeper.switchOn(applicationContext)) {
            this.a11yPrompted = false;
            com.eyecare.app.A11yKeeper.tickAsync(applicationContext);
        }
    }

    @Override // android.app.Service
    public void onCreate() {
        super.onCreate();
        Dbg.install(this);
        // 上次进程在休息中被杀掉时，媒体可能还停着：指纹没变就补恢复。
        try { com.eyecare.app.MediaGuard.recover(this); } catch (java.lang.Throwable ignored) { }
        createChannel();
        try {
            android.app.NotificationManager notificationManager = (android.app.NotificationManager) getSystemService("notification");
            if (notificationManager != null) {
                for (int i : NOTI_ID_OLD) {
                    notificationManager.cancel(i);
                }
                for (java.lang.String str : CH_OLD) {
                    try {
                        notificationManager.deleteNotificationChannel(str);
                    } catch (java.lang.Throwable unused) {
                    }
                }
            }
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "clean old noti", th);
        }
    }

    @Override // android.app.Service
    public int onStartCommand(android.content.Intent intent, int i, int i2) {
        startForeground(NOTI_ID, buildNoti());
        boolean freshStart = this.firstCommand;
        this.firstCommand = false;
        running = true;
        try { com.eyecare.app.Scheduler.cancelRecovery(this); } catch (java.lang.Throwable ignored) { }
        try {
            if (com.eyecare.app.Config.load(this, null).keepAlive) {
                com.eyecare.app.Scheduler.scheduleWatchdog(this);
            }
        } catch (java.lang.Throwable ignored) { }
        com.eyecare.app.History.maybeClean(this);
        java.lang.String action = ACTION_START;
        if (intent != null && intent.getAction() != null) {
            action = intent.getAction();
        }
        if (ACTION_END_BREAK.equals(action)) {
            if (com.eyecare.app.Overlay.get().isShowing()) {
                // 通知里的「结束休息」只关闭提醒页，不停服务、不碰总开关。
                com.eyecare.app.Overlay.get().dismissEarly();
            }
            return 1;
        }
        if (ACTION_STOP.equals(action)) {
            com.eyecare.app.Overlay.get().dismissEarly();
            stopSelf();
            return 2;
        }
        if (ACTION_INT_UP.equals(action) || ACTION_INT_DOWN.equals(action)) {
            int iStepFor = stepFor(com.eyecare.app.Config.load(this, null).interval);
            if (!ACTION_INT_UP.equals(action)) {
                iStepFor = -iStepFor;
            }
            shiftInterval(iStepFor);
            this.h.removeCallbacks(this.loop);
            this.loopPosted = false;
            this.h.post(this.loop);
            return 1;
        }
        com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(this, null);
        if (!configLoad.enabled) {
            stopSelf();
            return 2;
        }
        if (com.eyecare.app.Overlay.get().isShowing()) {
            if (breakTimedOut()) {
                android.util.Log.w(TAG, "break watchdog -> force finish");
                com.eyecare.app.Overlay.get().dismissEarly();
            }
            return 1;
        }
        if (ticking || pendingCheck != null) return 1;
        if (ACTION_BREAK_NOW.equals(action)) {
            tickNow(true);   // 手动「试一次」不受免打扰时段限制
        } else if (ACTION_TICK.equals(action)) {
            long j = configLoad.nextAt;
            if (j <= 0) {
                scheduleNext(false);
            } else if (java.lang.System.currentTimeMillis() >= j) {
                tickNow(false);
                if (!ticking && pendingCheck == null && Config.load(this, null).nextAt <= j) {
                    markTicked(com.eyecare.app.Config.load(this, null));
                }
            }
        } else {
            if (com.eyecare.app.Settings.prefs(this).getLong("breakStart", 0L) > 0) {
                android.util.Log.i(TAG, "break interrupted -> re-arm from now");
                com.eyecare.app.Settings.put(this, "lastTick", java.lang.Long.valueOf(java.lang.System.currentTimeMillis()), "breakStart", 0L);
                configLoad = com.eyecare.app.Config.load(this, null);
            }
            if (freshStart && configLoad.lastTick > 0 && configLoad.nextAt <= System.currentTimeMillis()) {
                long now = java.lang.System.currentTimeMillis();
                long gap = now - configLoad.lastTick;
                long intervalMs = ((long) java.lang.Math.max(INT_MIN, configLoad.interval)) * 1000L;
                if (gap > intervalMs) {
                    Dbg.i(TAG, "start gap=" + (gap / 1000) + "s, skip catchup");
                    long next = now + intervalMs;
                    Settings.put(this, "lastTick", java.lang.Long.valueOf(now),
                            "nextAt", java.lang.Long.valueOf(next));
                    configLoad.lastTick = now;
                    configLoad.nextAt = next;
                }
            }
            scheduleNext(false);
        }
        if (!this.loopPosted) {
            this.loopPosted = true;
            this.h.postDelayed(this.loop, 2000L);
        }
        return 1;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void scheduleNext(boolean z) {
        com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(this, null);
        long jMax = ((long) java.lang.Math.max(INT_MIN, configLoad.interval)) * 1000;
        long jCurrentTimeMillis = java.lang.System.currentTimeMillis();
        if (!z) {
            if (configLoad.nextAt > jCurrentTimeMillis) {
                jCurrentTimeMillis = configLoad.nextAt;
            } else if (configLoad.lastTick > 0) {
                jCurrentTimeMillis = java.lang.Math.max(jCurrentTimeMillis, configLoad.lastTick + jMax);
            } else {
                jCurrentTimeMillis += jMax;
            }
        }
        jCurrentTimeMillis = Config.reminderAt(configLoad, System.currentTimeMillis(),
                jCurrentTimeMillis, configLoad.interval);
        configLoad.nextAt = jCurrentTimeMillis;
        com.eyecare.app.Settings.put(this, "nextAt", java.lang.Long.valueOf(jCurrentTimeMillis));
        com.eyecare.app.Scheduler.schedule(this, jCurrentTimeMillis);
        updateNoti(configLoad);
        refreshWidget();
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void tickNow() {
        tickNow(false);
    }

    private void tickNow(boolean manual) {
        if (pendingCheck != null || ticking || Overlay.get().isShowing()) return;
        Config cfg = Config.load(this, null);
        if (!"usage".equals(cfg.fgSource) && (manual || !Config.inQuiet(cfg, System.currentTimeMillis()))
                && ScreenState.skipReason(this) == null) {
            Runnable timeout = new Runnable() {
                @Override public void run() {
                    if (pendingCheck != this) return;
                    pendingCheck = null;
                    Dbg.i(TAG, "foreground refresh timeout");
                    finishCheck(manual, null);
                }
            };
            pendingCheck = timeout;
            if (A11yService.refreshForReminder(() -> {
                if (pendingCheck != timeout) return;
                pendingCheck = null;
                h.removeCallbacks(timeout);
                finishCheck(manual, A11yEvents.publishCurrent());
            })) {
                h.postDelayed(timeout, 600L);
                return;
            }
            pendingCheck = null;
        }
        Foreground.Snap snapshot = Foreground.resolveSnap(this, cfg.fgSource);
        if (snapshot != null && snapshot.src == Foreground.Src.A11Y_EVENT
                && System.currentTimeMillis() - snapshot.at > 2500L
                && !"a11y".equals(cfg.fgSource)) {
            Foreground.Snap usage = Foreground.usageSnap(this);
            snapshot = usage;
        }
        deliverTick(manual, snapshot);
    }

    private void finishCheck(boolean manual, Foreground.Snap fresh) {
        Config cfg = Config.load(this, null);
        if (!cfg.enabled || (!manual && cfg.nextAt > System.currentTimeMillis())) return;
        if ("usage".equals(cfg.fgSource) || (fresh == null && !"a11y".equals(cfg.fgSource)))
            fresh = Foreground.usageSnap(this);
        deliverTick(manual, fresh);
    }

    private void deliverTick(boolean manual, Foreground.Snap fgSnap) {
        if (this.ticking) {
            android.util.Log.i(TAG, "tick skipped (busy)");
            return;
        }
        if (com.eyecare.app.Overlay.get().isShowing()) {
            android.util.Log.i(TAG, "tick skipped (overlay)");
            return;
        }
        com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(this, null);
        final long jCurrentTimeMillis = java.lang.System.currentTimeMillis();
        long jQuietEnd = com.eyecare.app.Config.quietEndAt(configLoad, jCurrentTimeMillis);
        if (!manual && jQuietEnd > 0L) {
            // 免打扰时段：完全不提醒，也不留记录；排到结束之后重新计时
            long jNext = Config.nextReminder(configLoad, jCurrentTimeMillis, configLoad.interval);
            configLoad.nextAt = jNext;
            com.eyecare.app.Settings.put(this, "nextAt", java.lang.Long.valueOf(jNext));
            com.eyecare.app.Scheduler.schedule(this, jNext);
            updateNoti(configLoad);
            return;
        }
        java.lang.String strSkipReason = com.eyecare.app.ScreenState.skipReason(this);
        if (strSkipReason != null) {
            recordSkip(configLoad, null, strSkipReason);
            return;
        }
        Foreground.Snap usage = Foreground.usageSnap(this);
        String usagePkg = usage == null ? null : usage.pkg;
        if (!"a11y".equals(configLoad.fgSource) && (fgSnap == null || !fgSnap.eligible)
                && Foreground.plausiblePkg(usagePkg) && A11yService.isAlive()) {
            // A stale launcher snapshot must not override a verified active viewer.
            android.view.accessibility.AccessibilityNodeInfo tg = A11yService.focusedRoot(usagePkg);
            if (tg != null) {
                tg.recycle();
                fgSnap = usage;
                Dbg.i(TAG, "foreground confirmed via usage + focused window");
            }
        }
        if (fgSnap == null || fgSnap.pkg == null || fgSnap.pkg.isEmpty()) {
            com.eyecare.app.FgRing.dump("miss", 60000L);
            recordSkip(configLoad, null, "no_foreground");
            return;
        }
        final java.lang.String strResolve = fgSnap.pkg;
        int match = Config.quietMatch(configLoad, fgSnap);
        boolean primaryHit = match == 1;
        boolean focusHit = match == 2;
        boolean zInWhitelist = primaryHit || focusHit;
        java.lang.StringBuilder sb = new java.lang.StringBuilder("fg=");
        sb.append(strResolve);
        sb.append(" src=").append(fgSnap.srcName());
        sb.append(" eligible=").append(fgSnap.eligible);
        sb.append(" win=").append(fgSnap.win);
        sb.append(" d=").append(fgSnap.display);
        sb.append(" multi=").append(fgSnap.multi);
        sb.append(" obs=").append(fgSnap.obscured);
        sb.append(" reason=").append(fgSnap.reason);
        sb.append(" focus=").append(fgSnap.focusedPkg);
        sb.append(" float=").append(fgSnap.floating);
        sb.append(" pip=").append(fgSnap.pip);
        sb.append(" split=").append(fgSnap.split);
        sb.append(" age=").append(jCurrentTimeMillis - fgSnap.at);
        sb.append(primaryHit ? " whitelist=pri" : (focusHit ? " whitelist=focus" : " whitelist="));
        sb.append("");
        sb.append(configLoad.whitelist.size());
        sb.append(zInWhitelist ? " hit" : "");
        sb.append(" [a11y=");
        sb.append(com.eyecare.app.Foreground.fromA11y());
        sb.append(" usage=");
        sb.append(usagePkg);
        sb.append("]");
        com.eyecare.app.Dbg.i(TAG, sb.toString());
        if (zInWhitelist) {
            com.eyecare.app.FgRing.dump("whitelist", 300000L);
            recordSkip(configLoad, focusHit ? fgSnap.focusedPkg : strResolve, "whitelist");
            return;
        }
        if ("notify".equals(configLoad.mode)) {
            sendBreakNotification(configLoad);
            com.eyecare.app.HistRow histRow = new com.eyecare.app.HistRow();
            histRow.ts = jCurrentTimeMillis;
            histRow.pkg = strResolve;
            histRow.status = "ok";
            histRow.breakSec = 0;
            histRow.mode = "notify";
            com.eyecare.app.History.get(this).insert(histRow);
            markTicked(configLoad);
            return;
        }
        if (!com.eyecare.app.Permissions.hasOverlay(this)) {
            notifyFallback(configLoad);
            com.eyecare.app.HistRow histRow2 = new com.eyecare.app.HistRow();
            histRow2.ts = jCurrentTimeMillis;
            histRow2.pkg = strResolve;
            histRow2.status = "failed";
            histRow2.reason = "no_overlay";
            histRow2.mode = "fallback";
            com.eyecare.app.History.get(this).insert(histRow2);
            markTicked(configLoad);
            return;
        }
        com.eyecare.app.FgRing.dump("break", 300000L);
        com.eyecare.app.Settings.put(this, "lastBreakPkg", strResolve);
        this.ticking = true;
        beginBreak(jCurrentTimeMillis, configLoad.breakSec);
        final com.eyecare.app.Config cfgShow = configLoad;
        final String pkgShow = strResolve;
        final long tsShow = jCurrentTimeMillis;
        if (configLoad.pauseMedia && TelegramVideo.supports(pkgShow)
                && MediaGuard.available(this) && A11yService.isAlive()) {
            boolean mixed = MediaGuard.hasBackgroundSession(this, pkgShow);
            TelegramVideo t = new TelegramVideo(this, pkgShow, mixed);
            telegram = t;
            if (mixed) {
                MediaGuard.snapshot(this);
                MediaGuard.beginSessions(this, java.lang.Math.max(BK_MIN, configLoad.breakSec), t);
            }
            Runnable timeout = () -> {
                if (telegram != t) return;
                if (mixed) {
                    t.cancelPreparation();
                    showNow(cfgShow, pkgShow, tsShow);
                    return;
                }
                finishTelegram();
                showWithMedia(cfgShow, pkgShow, tsShow);
            };
            h.postDelayed(timeout, 4000);
            t.prepare(h, () -> {
                h.removeCallbacks(timeout);
                if (telegram == t) showWithMedia(cfgShow, pkgShow, tsShow);
            });
            return;
        }
        showWithMedia(cfgShow, pkgShow, tsShow);
    }

    private void showWithMedia(Config configLoad, String pkgShow, long tsShow) {
        Config cfgShow = configLoad;
        if (telegram != null && telegram.handlesMedia()) {
            showNow(cfgShow, pkgShow, tsShow);
            return;
        }
        // 先把提醒页交给 WindowManager，再启动媒体暂停：
        // 用户先看到页面，暂停动作随后发生；若浮窗被拒绝/秒关，ticking=false，绝不补启动。
        // 盖页之前先记一笔“当时有没有声音”：这类视频被全屏页面盖住会自己暂停，
        // 结束时靠这一笔决定要不要补一次播放。
        if (configLoad.pauseMedia && com.eyecare.app.MediaGuard.available(this)) {
            com.eyecare.app.MediaGuard.snapshot(this);
        }
        boolean shown = showNow(cfgShow, pkgShow, tsShow);
        if (shown && this.ticking && configLoad.pauseMedia) {
            int breakSec = java.lang.Math.max(BK_MIN, configLoad.breakSec);
            // 有通知使用权时走严格路径：只碰此刻在播放的会话，暂停后记指纹，
            // 休息结束只恢复指纹没变的那几条；不发全局媒体键。
            if (com.eyecare.app.MediaGuard.available(this)) {
                com.eyecare.app.MediaGuard.begin(this, breakSec);
            } else {
                android.util.Log.i(TAG, "media pause skipped (no notification access)");
            }
        }
    }

    private long loopDelayMs(long nextAt) {
        if (nextAt <= 0L) return 60000L;
        long wait = nextAt - java.lang.System.currentTimeMillis();
        return java.lang.Math.max(1000L, java.lang.Math.min(30000L, wait));
    }

    private void ensureLoop() {
        if (this.loopPosted) return;
        this.loopPosted = true;
        this.h.postDelayed(this.loop, 2000L);
    }

    private void refreshWidget() {
        try {
            com.eyecare.app.EyecareWidget.requestUpdate(this);
        } catch (java.lang.Throwable ignored) {
        }
        try {
            com.eyecare.app.RhythmWidget.requestUpdate(this);
        } catch (java.lang.Throwable ignored) {
        }
        try {
            com.eyecare.app.BackgroundWidget.requestUpdate(this);
        } catch (java.lang.Throwable ignored) {
        }
    }

    private boolean showNow(com.eyecare.app.Config configLoad, String strResolve, long jCurrentTimeMillis) {
        if (!com.eyecare.app.Overlay.get().show(this, configLoad, new com.eyecare.app.Overlay.Callback() { // from class: com.eyecare.app.ReminderService.2
            @Override // com.eyecare.app.Overlay.Callback
            public void onFinish(boolean z, int i) {
                com.eyecare.app.ReminderService.this.ticking = false;
                finishTelegram();
                com.eyecare.app.MediaGuard.end();
                com.eyecare.app.HistRow histRow3 = new com.eyecare.app.HistRow();
                histRow3.ts = jCurrentTimeMillis;
                histRow3.pkg = strResolve;
                histRow3.status = "ok";
                histRow3.mode = "overlay";
                histRow3.breakSec = java.lang.Math.max(0, i);
                histRow3.earlyExit = z;
                com.eyecare.app.History.get(com.eyecare.app.ReminderService.this).insert(histRow3);
                long jCurrentTimeMillis2 = java.lang.System.currentTimeMillis();
                Config current = Config.load(ReminderService.this, null);
                long jMax = Config.nextReminder(current, jCurrentTimeMillis2, current.interval);
                com.eyecare.app.Settings.put(com.eyecare.app.ReminderService.this, "lastTick", java.lang.Long.valueOf(jCurrentTimeMillis2), "nextAt", java.lang.Long.valueOf(jMax), "breakStart", 0L);
                com.eyecare.app.Scheduler.schedule(com.eyecare.app.ReminderService.this, jMax);
                com.eyecare.app.ReminderService reminderService = com.eyecare.app.ReminderService.this;
                reminderService.updateNoti(com.eyecare.app.Config.load(reminderService, null));
                com.eyecare.app.ReminderService.this.refreshWidget();
                if (com.eyecare.app.ReminderService.this.loopPosted) {
                    return;
                }
                com.eyecare.app.ReminderService.this.loopPosted = true;
                com.eyecare.app.ReminderService.this.h.postDelayed(com.eyecare.app.ReminderService.this.loop, 1000L);
            }
        })) {
            android.util.Log.w(TAG, "overlay rejected -> rollback");
            this.ticking = false;
            finishTelegram();
            com.eyecare.app.MediaGuard.end();
            com.eyecare.app.Settings.put(this, "breakStart", 0L);
            markTicked(com.eyecare.app.Config.load(this, null));
            if (this.loopPosted) {
                return false;
            }
            this.loopPosted = true;
            this.h.postDelayed(this.loop, 2000L);
            return false;
        }
        if (com.eyecare.app.Overlay.get().isShowing()) {
            updateNoti(com.eyecare.app.Config.load(this, null));
        }
        return true;
    }

    private void beginBreak(long j, int i) {
        this.h.removeCallbacks(this.loop);
        this.loopPosted = false;
        com.eyecare.app.Settings.put(this, "nextAt", 0L, "breakStart", java.lang.Long.valueOf(j));
        com.eyecare.app.Scheduler.schedule(this, j + (((long) (java.lang.Math.max(BK_MIN, i) + 60)) * 1000));
    }

    private boolean breakTimedOut() {
        long j = com.eyecare.app.Settings.prefs(this).getLong("breakStart", 0L);
        if (j <= 0) {
            return false;
        }
        return java.lang.System.currentTimeMillis() - j > ((long) (java.lang.Math.max(BK_MIN, com.eyecare.app.Config.load(this, null).breakSec) + 45)) * 1000;
    }

    private void shiftInterval(int i) {
        com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(this, null);
        int iMax = java.lang.Math.max(INT_MIN, java.lang.Math.min(INT_MAX, configLoad.interval));
        int iMax2 = java.lang.Math.max(INT_MIN, java.lang.Math.min(INT_MAX, iMax + i));
        if (iMax2 == iMax) {
            updateNoti(configLoad);
            return;
        }
        int i2 = iMax2 - iMax;
        if (com.eyecare.app.Overlay.get().isShowing()) {
            com.eyecare.app.Settings.put(this, "intervalSec", java.lang.Integer.valueOf(iMax2), "interval", java.lang.Integer.valueOf(java.lang.Math.max(1, iMax2 / 60)));
            updateNoti(com.eyecare.app.Config.load(this, null));
            refreshWidget();
            return;
        }
        long jCurrentTimeMillis = java.lang.System.currentTimeMillis();
        long jMax = java.lang.Math.max(15000 + jCurrentTimeMillis, configLoad.nextAt > 0 ? configLoad.nextAt + (((long) i2) * 1000) : jCurrentTimeMillis + (((long) iMax2) * 1000));
        jMax = Config.reminderAt(configLoad, jCurrentTimeMillis, jMax, iMax2);
        com.eyecare.app.Settings.put(this, "intervalSec", java.lang.Integer.valueOf(iMax2), "interval", java.lang.Integer.valueOf(java.lang.Math.max(1, iMax2 / 60)), "nextAt", java.lang.Long.valueOf(jMax));
        com.eyecare.app.Scheduler.schedule(this, jMax);
        updateNoti(com.eyecare.app.Config.load(this, null));
        refreshWidget();
        android.util.Log.i(TAG, "interval " + iMax + " -> " + iMax2 + " next in " + ((jMax - jCurrentTimeMillis) / 1000) + "s");
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void markTicked(com.eyecare.app.Config config) {
        long jCurrentTimeMillis = java.lang.System.currentTimeMillis();
        long jMax = Config.nextReminder(config, jCurrentTimeMillis, config.interval);
        config.lastTick = jCurrentTimeMillis;
        config.nextAt = jMax;
        com.eyecare.app.Settings.put(this, "lastTick", java.lang.Long.valueOf(jCurrentTimeMillis), "nextAt", java.lang.Long.valueOf(jMax));
        com.eyecare.app.Scheduler.schedule(this, jMax);
        updateNoti(config);
        refreshWidget();
    }

    private void recordSkip(com.eyecare.app.Config config, java.lang.String str, java.lang.String str2) {
        com.eyecare.app.HistRow histRow = new com.eyecare.app.HistRow();
        histRow.ts = java.lang.System.currentTimeMillis();
        histRow.pkg = str == null ? "" : str;
        histRow.status = "skipped";
        histRow.reason = str2;
        com.eyecare.app.History.get(this).insert(histRow);
        android.util.Log.i(TAG, "skip " + str2 + " pkg=" + str);
        markTicked(config);
    }

    private void sendBreakNotification(com.eyecare.app.Config config) {
        try {
            android.app.NotificationManager notificationManager = (android.app.NotificationManager) getSystemService("notification");
            android.app.PendingIntent activity = android.app.PendingIntent.getActivity(this, 7, new android.content.Intent(this, (java.lang.Class<?>) com.eyecare.app.MainActivity.class), 201326592);
            android.app.Notification.Builder builder = new android.app.Notification.Builder(this, CH);
            builder.setSmallIcon(com.eyecare.app.R.drawable.ic_timer).setContentTitle(config.title).setContentText(config.message).setStyle(new android.app.Notification.BigTextStyle().bigText(config.message)).setContentIntent(activity).setAutoCancel(true);
            notificationManager.notify(2403, builder.build());
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "break noti", th);
        }
    }

    private void notifyFallback(com.eyecare.app.Config config) {
        try {
            android.app.NotificationManager notificationManager = (android.app.NotificationManager) getSystemService("notification");
            android.app.Notification.Builder builder = new android.app.Notification.Builder(this, CH);
            builder.setSmallIcon(com.eyecare.app.R.drawable.ic_timer).setContentTitle(config.title).setContentText("缺少悬浮窗权限，本次改为通知提醒").setAutoCancel(true);
            notificationManager.notify(2402, builder.build());
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "fallback noti", th);
        }
    }

    private void createChannel() {
        ensureChannel(this);
        try {
            android.app.NotificationManager notificationManager = (android.app.NotificationManager) getSystemService("notification");
            if (notificationManager != null) {
                for (java.lang.String str : CH_OLD) {
                    try {
                        notificationManager.deleteNotificationChannel(str);
                    } catch (java.lang.Throwable unused) {
                    }
                }
            }
        } catch (java.lang.Throwable unused2) {
        }
    }

    static void ensureChannel(android.content.Context context) {
        try {
            android.app.NotificationManager notificationManager = (android.app.NotificationManager) context.getSystemService("notification");
            if (notificationManager == null) {
                return;
            }
            android.app.NotificationChannel notificationChannel = new android.app.NotificationChannel(CH, "护眼计时", 4);
            notificationChannel.setShowBadge(false);
            notificationChannel.enableVibration(false);
            notificationChannel.setSound(null, null);
            notificationManager.createNotificationChannel(notificationChannel);
            android.app.NotificationChannel notificationChannel2 = new android.app.NotificationChannel(CH_STATE, "护眼状态", 2);
            notificationChannel2.setShowBadge(false);
            notificationChannel2.enableVibration(false);
            notificationChannel2.setSound(null, null);
            notificationManager.createNotificationChannel(notificationChannel2);
        } catch (java.lang.Throwable unused) {
        }
    }

    private android.app.Notification buildNoti() {
        return buildNoti(com.eyecare.app.Config.load(this, null));
    }

    /* JADX INFO: Access modifiers changed from: private */
    public android.app.Notification buildNoti(com.eyecare.app.Config config) {
        java.lang.String str;
        android.app.PendingIntent activity = android.app.PendingIntent.getActivity(this, 1, new android.content.Intent(this, (java.lang.Class<?>) com.eyecare.app.MainActivity.class), 201326592);
        android.app.PendingIntent service = android.app.PendingIntent.getService(this, 2, new android.content.Intent(this, (java.lang.Class<?>) com.eyecare.app.ReminderService.class).setAction(ACTION_BREAK_NOW), 201326592);
        android.app.PendingIntent endBreak = android.app.PendingIntent.getService(this, 5, new android.content.Intent(this, (java.lang.Class<?>) com.eyecare.app.ReminderService.class).setAction(ACTION_END_BREAK), 201326592);
        android.app.PendingIntent service3 = android.app.PendingIntent.getService(this, 4, new android.content.Intent(this, (java.lang.Class<?>) com.eyecare.app.ReminderService.class).setAction(ACTION_INT_UP), 201326592);
        android.app.PendingIntent service4 = android.app.PendingIntent.getService(this, BK_MIN, new android.content.Intent(this, (java.lang.Class<?>) com.eyecare.app.ReminderService.class).setAction(ACTION_INT_DOWN), 201326592);
        boolean zIsShowing = com.eyecare.app.Overlay.get().isShowing();
        if (!config.enabled) {
            str = "已暂停 · 点此打开";
        } else if (zIsShowing) {
            str = "护眼休息中 · 结束后重新计时";
        } else {
            str = "下次 " + com.eyecare.app.Util.upcoming(config.nextAt) + " · 每 " + com.eyecare.app.Util.durBrief(java.lang.Math.max(INT_MIN, config.interval));
        }
        java.lang.String str2 = config.enabled ? "护眼助手" : "护眼助手已暂停";
        // 常驻通知里带一眼今天的使用概况；只读本地缓存，算不出来就不显示。
        java.lang.String usageSub = null;
        try {
            if (com.eyecare.app.usage.UsageEngine.available(this)) {
                com.eyecare.app.usage.UsageEngine.DayUse du =
                        com.eyecare.app.usage.UsageEngine.today(this);
                long cont = com.eyecare.app.usage.UsageEngine.continuousUseMs(this);
                if (du != null) {
                    usageSub = "今日亮屏 " + com.eyecare.app.Util.durBrief(
                            (int) java.lang.Math.min(java.lang.Integer.MAX_VALUE, du.screenOnMs / 1000L))
                            + " · 连续用眼 " + com.eyecare.app.Util.durBrief(
                            (int) java.lang.Math.min(java.lang.Integer.MAX_VALUE, cont / 1000L));
                }
            }
        } catch (java.lang.Throwable ignored) {
        }
        android.app.Notification.Builder builder = new android.app.Notification.Builder(this, CH_STATE);
        String breakLabel = zIsShowing ? "结束休息" : "开始休息";
        android.app.PendingIntent breakAction = zIsShowing ? endBreak : service;
        builder.setSmallIcon(com.eyecare.app.R.drawable.ic_timer).setContentTitle(str2).setContentText(str).setContentIntent(activity).setOngoing(true).setOnlyAlertOnce(true).setCategory("stopwatch").addAction(new android.app.Notification.Action.Builder((android.graphics.drawable.Icon) null, "−" + stepLabel(java.lang.Math.max(INT_MIN, config.interval)), service4).build()).addAction(new android.app.Notification.Action.Builder((android.graphics.drawable.Icon) null, "＋" + stepLabel(java.lang.Math.max(INT_MIN, config.interval)), service3).build()).addAction(new android.app.Notification.Action.Builder((android.graphics.drawable.Icon) null, breakLabel, breakAction).build());
        if (usageSub != null) builder.setSubText(usageSub);
        this.h.removeCallbacks(this.notiRefresh);
        if (config.enabled && !zIsShowing && config.nextAt > java.lang.System.currentTimeMillis()) {
            builder.setShowWhen(true).setWhen(config.nextAt).setUsesChronometer(true).setChronometerCountDown(true);
            this.h.postDelayed(this.notiRefresh, java.lang.Math.max(1500L, (config.nextAt - java.lang.System.currentTimeMillis()) + 1200));
        } else {
            builder.setShowWhen(false);
            builder.setUsesChronometer(false);
            builder.setWhen(0L);
        }
        return builder.build();
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void updateNoti(com.eyecare.app.Config config) {
        try {
            ((android.app.NotificationManager) getSystemService("notification")).notify(NOTI_ID, buildNoti(config));
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "update noti", th);
        }
    }

    @Override // android.app.Service
    public void onTaskRemoved(android.content.Intent intent) {
        try {
            com.eyecare.app.Config configLoad = com.eyecare.app.Config.load(this, null);
            if (configLoad.keepAlive && configLoad.enabled) {
                android.util.Log.i(TAG, "task removed -> recovery alarm");
                com.eyecare.app.Scheduler.scheduleRecovery(this);
            }
        } catch (java.lang.Throwable th) {
            android.util.Log.w(TAG, "task removed", th);
        }
        super.onTaskRemoved(intent);
    }

    @Override // android.app.Service
    public void onDestroy() {
        running = false;
        pendingCheck = null;
        try { com.eyecare.app.Scheduler.cancelWatchdog(this); } catch (java.lang.Throwable ignored) { }
        finishTelegram();
        this.h.removeCallbacksAndMessages(null);
        com.eyecare.app.Overlay.get().dismissEarly();
        // 服务被系统回收时也必须把这一轮暂停的媒体放回去，不能留成永久暂停。
        try { com.eyecare.app.MediaGuard.endSync(); } catch (java.lang.Throwable ignored) { }
        super.onDestroy();
    }
}
