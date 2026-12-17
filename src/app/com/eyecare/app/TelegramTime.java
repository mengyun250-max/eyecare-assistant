package com.eyecare.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** PhotoViewer's AccDescrPlayerDuration contains two minute/second pairs. */
final class TelegramTime {
    private static final Pattern NUMBER = Pattern.compile("\\p{Nd}+");
    final int position, duration;

    private TelegramTime(int position, int duration) {
        this.position = position;
        this.duration = duration;
    }

    // Only reverse the two pairs for the observed Chinese connector.
    static boolean totalFirst(CharSequence text) {
        if (text == null || text.length() > 160) return false;
        String s = text.toString();
        int at = s.indexOf("中的");
        if (at < 0 || at != s.lastIndexOf("中的")) return false;
        Matcher digits = NUMBER.matcher(s);
        return digits.find() && digits.find() && digits.end() <= at
                && digits.find() && digits.start() >= at + 2;
    }

    static TelegramTime parse(CharSequence text) {
        if (text == null || text.length() > 160) return null;
        Matcher m = NUMBER.matcher(text);
        int[] parts = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!m.find() || m.group().length() > 4) return null;
            parts[i] = Integer.parseInt(m.group());
        }
        if (m.find() || parts[1] >= 60 || parts[3] >= 60) return null;
        int pos = parts[0] * 60 + parts[1], total = parts[2] * 60 + parts[3];
        if (totalFirst(text)) {
            int swap = total;
            total = pos;
            pos = swap;
        }
        return pos < total ? new TelegramTime(pos, total) : null;
    }

    // Diagnostics are limited to the verified player seek bar. Preserve time
    // units and separators, never arbitrary node text or long digit sequences.
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)minutes?|seconds?|hours?|mins?|secs?|hrs?|of|out|total|elapsed|remaining"
            + "|[小时時分秒钟鐘共总總计計的中已播放剩余餘長长度間间過过用還还到和为為约約之在]"
            + "|[\\p{Zs}:：/／.,，。、()（）%％+~–—\\-]|\\p{Nd}+");

    static String describe(CharSequence input) {
        if (input == null) return "null";
        if (input.length() > 160) return "oversize";
        String text = input.toString().trim();
        if (text.isEmpty()) return "empty";
        Matcher digits = NUMBER.matcher(text);
        int count = 0;
        int[] p = new int[4];
        while (digits.find()) {
            if (digits.group().length() > 4 || ++count > 8) return "redacted";
            if (count <= 4) p[count - 1] = Integer.parseInt(digits.group());
        }
        if (count == 4 && totalFirst(text)) {
            p = new int[]{p[2], p[3], p[0], p[1]};
        }
        String reason = count != 4 ? "groups" : p[1] >= 60 || p[3] >= 60 ? "seconds"
                : p[0] == p[2] && p[1] == p[3] ? "equal"
                : p[0] * 60 + p[1] > p[2] * 60 + p[3] ? "position-over-total" : "ok";
        StringBuilder safe = new StringBuilder();
        Matcher token = TOKEN.matcher(text);
        for (int i = 0; i < text.length();) {
            token.region(i, text.length());
            if (token.lookingAt()) {
                safe.append(token.group());
                i = token.end();
            } else {
                char ch = text.charAt(i++);
                if (Character.getType(ch) == Character.FORMAT || ch == 0xa0)
                    safe.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                else safe.append('?');
            }
        }
        return "groups=" + count + " reason=" + reason + " time=[" + safe + "]";
    }

    boolean mixedReady(TelegramTime next, boolean sessionsStopped, boolean audible) {
        return sessionsStopped && audible && advanced(next);
    }

    boolean plausibleStop(TelegramTime stopped) {
        return stopped != null && duration == stopped.duration
                && stopped.position >= position && stopped.position - position <= 3;
    }

    boolean advanced(TelegramTime next) {
        return next != null && duration == next.duration && next.position > position
                && next.position <= position + 3 && duration - next.position >= 3;
    }

    boolean unchanged(TelegramTime next) {
        return next != null && duration == next.duration && position == next.position;
    }
}
