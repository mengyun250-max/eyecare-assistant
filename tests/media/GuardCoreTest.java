package com.eyecare.app;

import java.util.ArrayList;
import java.util.List;

/** MediaGuardCore 的回归测试；不依赖 Android，直接 javac + java 跑。 */
public final class GuardCoreTest {

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        String s = null;

        // 1. 只有播放/缓冲才允许发暂停
        check("playing is pausable", MediaGuardCore.shouldPause(MediaGuardCore.STATE_PLAYING));
        check("buffering is pausable", MediaGuardCore.shouldPause(MediaGuardCore.STATE_BUFFERING));
        check("paused not pausable", !MediaGuardCore.shouldPause(MediaGuardCore.STATE_PAUSED));
        check("stopped not pausable", !MediaGuardCore.shouldPause(MediaGuardCore.STATE_STOPPED));

        // 2. 指纹一致才算我们的
        MediaGuardCore.Owned o = new MediaGuardCore.Owned("a.b", 1000L, 500L, 10L, 1);
        check("exact fp owned", MediaGuardCore.ownedByUs(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 1000L, 500L)));
        check("jitter within tolerance", MediaGuardCore.ownedByUs(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 2500L, 500L)));
        check("drift beyond tolerance rejected", !MediaGuardCore.ownedByUs(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 5000L, 500L)));
        check("updated changed rejected", !MediaGuardCore.ownedByUs(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 1000L, 900L)));
        check("playing rejected", !MediaGuardCore.ownedByUs(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PLAYING, 1000L, 500L)));
        check("other pkg rejected", !MediaGuardCore.ownedByUs(o,
                new MediaGuardCore.Fp("c.d", MediaGuardCore.STATE_PAUSED, 1000L, 500L)));

        // 3. 用户播放后又暂停：位置前进 -> 不恢复
        MediaGuardCore.Fp afterUserPlayPause =
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 61000L, 777L);
        check("user touched session -> no resume",
                !MediaGuardCore.ownedByUs(o, afterUserPlayPause));
        check("user touched session -> no match",
                MediaGuardCore.matchOwned(list(o), "a.b", afterUserPlayPause) < 0);

        // 3b. 恢复放宽匹配：播放器把 PAUSED 重报成 STOPPED/NONE 仍算我们停的
        check("resume match paused", MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 1000L, 500L)));
        check("resume match stopped", MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_STOPPED, 2500L, 500L)));
        check("resume match none", MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_NONE, 0L, 500L)));
        check("resume match playing rejected", !MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PLAYING, 1000L, 500L)));
        check("resume match updated changed rejected", !MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 1000L, 900L)));
        check("resume match drift rejected", !MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 5000L, 500L)));
        check("resume match other pkg rejected", !MediaGuardCore.resumeMatch(o,
                new MediaGuardCore.Fp("c.d", MediaGuardCore.STATE_STOPPED, 1000L, 500L)));

        // 4. 同名多会话歧义 -> 不恢复
        MediaGuardCore.Owned twin = new MediaGuardCore.Owned("a.b", 1000L, 500L, 10L, 1);
        MediaGuardCore.Fp same = new MediaGuardCore.Fp("a.b", MediaGuardCore.STATE_PAUSED, 1000L, 500L);
        List<MediaGuardCore.Owned> twins = new ArrayList<MediaGuardCore.Owned>();
        twins.add(o);
        twins.add(twin);
        check("ambiguous match rejected", MediaGuardCore.matchOwned(twins, "a.b", same) < 0);

        // 5. 认领：保留原暂停时间，round 可刷新
        MediaGuardCore.Owned adopted = MediaGuardCore.adopt(o, same);
        check("adopt keeps atMs", adopted != null && adopted.atMs == 10L);
        // adopt 只负责指纹校验与取值，轮次由调用方重写（见 MediaGuard.pauseRound）
        check("adopt keeps round", adopted != null && adopted.round == 1);
        check("adopt rejects changed", MediaGuardCore.adopt(o, afterUserPlayPause) == null);

        // 6. 持久化往返 + 坏行丢弃
        List<MediaGuardCore.Owned> src = new ArrayList<MediaGuardCore.Owned>();
        src.add(o);
        src.add(new MediaGuardCore.Owned("x.y", 42L, 43L, 44L, 2));
        s = MediaGuardCore.encode(src);
        List<MediaGuardCore.Owned> back = MediaGuardCore.decode(s);
        check("encode/decode size", back.size() == 2);
        check("encode/decode pkg", back.get(1).pkg.equals("x.y"));
        check("encode/decode numbers", back.get(0).position == 1000L
                && back.get(0).updated == 500L && back.get(0).atMs == 10L
                && back.get(0).round == 1);
        check("decode drops junk", MediaGuardCore.decode("bad\n\na.b|1|2|3|4").size() == 1);
        check("decode null safe", MediaGuardCore.decode(null).isEmpty());
        List<MediaGuardCore.Owned> audioOnly = new ArrayList<MediaGuardCore.Owned>();
        audioOnly.add(new MediaGuardCore.Owned("x.y", 0L, MediaGuardCore.AUDIO_ONLY, 44L, 2));
        String enc2 = MediaGuardCore.encode(audioOnly);
        List<MediaGuardCore.Owned> back2 = MediaGuardCore.decode(enc2);
        check("AUDIO_ONLY roundtrip", back2.size() == 1
                && back2.get(0).updated == MediaGuardCore.AUDIO_ONLY);

        // 7. 崩溃补恢复的时间窗
        check("fresh recoverable", !MediaGuardCore.tooOldToRecover(
                new MediaGuardCore.Owned("a.b", 1L, 2L, System.currentTimeMillis(), 1),
                System.currentTimeMillis()));
        check("stale not recoverable", MediaGuardCore.tooOldToRecover(
                new MediaGuardCore.Owned("a.b", 1L, 2L,
                        System.currentTimeMillis() - 7L * 3600L * 1000L, 1),
                System.currentTimeMillis()));

        check("call: cellular in call", MediaGuardCore.callActive(2));
        check("call: voip mode", MediaGuardCore.callActive(3));
        check("call: normal mode", !MediaGuardCore.callActive(0));
        check("call: ringtone not a call", !MediaGuardCore.callActive(1));
        check("call: busy/offhook legacy", !MediaGuardCore.callActive(4));
        check("call: unknown mode ignored", !MediaGuardCore.callActive(-1));

        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static List<MediaGuardCore.Owned> list(MediaGuardCore.Owned o) {
        List<MediaGuardCore.Owned> l = new ArrayList<MediaGuardCore.Owned>();
        l.add(o);
        return l;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}
