package com.earthpanda.karaoketv;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A timed text file supplied by the user. Times and player positions are in milliseconds. */
final class LyricTimeline {
    private static final Pattern TIME = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET = Pattern.compile("(?i)^\\[offset:([+-]?\\d{1,8})\\]$");
    private final long[] times;
    private final String[] lines;

    private LyricTimeline(TreeMap<Long, String> cues) {
        times = new long[cues.size()]; lines = new String[cues.size()];
        int i = 0;
        for (Map.Entry<Long, String> cue : cues.entrySet()) {
            times[i] = cue.getKey(); lines[i] = cue.getValue(); i++;
        }
    }

    static LyricTimeline parse(String text) {
        if (text == null) throw new IllegalArgumentException("歌词文件为空");
        List<Long> times = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        long offset = 0;
        for (String raw : text.replace("\uFEFF", "").split("\\r?\\n")) {
            String line = raw.trim();
            Matcher offsetMatch = OFFSET.matcher(line);
            if (offsetMatch.matches()) { offset = Long.parseLong(offsetMatch.group(1)); continue; }
            Matcher match = TIME.matcher(line);
            int end = 0;
            List<Long> lineTimes = new ArrayList<>();
            while (match.find() && match.start() == end) {
                int seconds = Integer.parseInt(match.group(2));
                if (seconds >= 60) throw new IllegalArgumentException("歌词时间格式不正确");
                String fraction = match.group(3);
                long millis = fraction == null ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
                lineTimes.add(Long.parseLong(match.group(1)) * 60_000L + seconds * 1_000L + millis);
                end = match.end();
            }
            if (lineTimes.isEmpty()) continue;
            String value = line.substring(end).trim();
            for (long time : lineTimes) {
                if (times.size() >= 5000) throw new IllegalArgumentException("歌词时间行过多");
                times.add(time); lines.add(value);
            }
        }
        if (times.isEmpty()) throw new IllegalArgumentException("没有找到带时间的歌词");
        TreeMap<Long, String> cues = new TreeMap<>();
        for (int i = 0; i < times.size(); i++) {
            long time = Math.max(0, times.get(i) + offset);
            String previous = cues.get(time), value = lines.get(i);
            if (previous == null || previous.isEmpty()) cues.put(time, value);
            else if (!value.isEmpty() && !previous.equals(value)) cues.put(time, previous + "\n" + value);
        }
        return new LyricTimeline(cues);
    }

    String at(long positionMs) {
        int low = 0, high = times.length - 1, found = -1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (times[middle] <= positionMs) { found = middle; low = middle + 1; }
            else high = middle - 1;
        }
        return found < 0 ? "" : lines[found];
    }
}
