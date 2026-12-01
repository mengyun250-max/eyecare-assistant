package com.eyecare.app;

import android.content.Context;

/**
 * 提醒页门面：按 Config.uiStyle 决定用「全屏」还是「卡片」。
 * 两套实现各自独立（OverlayFull / OverlayCard），这里只做转发，
 * 调用方（ReminderService / MainActivity）一行都不用改。
 */
class Overlay {

    /**
     * @param early 是否被提前结束（双击）
     * @param secs  这次真正走过的秒数（屏幕上跳过的次数），写历史用；不是设置值
     */
    interface Callback { void onFinish(boolean early, int secs); }

    private static Overlay inst;

    static synchronized Overlay get() {
        if (inst == null) inst = new Overlay();
        return inst;
    }

    boolean isShowing() {
        return OverlayFull.get().isShowing() || OverlayCard.get().isShowing();
    }

    /**
     * @return true 表示这次请求已被受理：要么正在显示（结束时会回调），
     *         要么已经立刻回调过（建窗失败）。false 表示两个实现都因为「已经在显示」
     *         直接拒绝了 —— 这时不会有任何回调，调用方必须自己收尾。
     */
    boolean show(Context c, Config cfg, Callback callback) {
        if ("card".equals(cfg.uiStyle)) {
            return OverlayCard.get().show(c, cfg, callback);
        }
        return OverlayFull.get().show(c, cfg, callback);
    }

    void dismissEarly() {
        // 两个都调：各自内部判空，谁在显示就关谁
        OverlayFull.get().dismissEarly();
        OverlayCard.get().dismissEarly();
    }

    /** 更新正在显示的提醒页；已关闭则静默忽略。 */
    void updateText(String title, String message) {
        OverlayFull.get().updateText(title, message);
        OverlayCard.get().updateText(title, message);
    }
}
