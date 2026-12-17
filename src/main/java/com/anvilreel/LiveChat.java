package com.anvilreel;

import java.util.ArrayDeque;

/**
 * Viewers' lines from your live stream's chat on Anvil, shown in the game's chat box on this computer
 * only (never sent to the game, never recorded: {@link SceneTape#chat} skips {@link #MARK}). Plain text,
 * one line a second at most; a burst past {@link #QUEUE} becomes "+N more on Anvil".
 */
final class LiveChat {
	/** Starts every line: a console line can't come from another player, and a viewer's text has no tags to fake it. */
	static final String MARK = "<col=3fa7d6>[Anvil] ";
	static final int MAX = 80, NAME = 20, QUEUE = 3;
	static final long GAP_MS = 1_000, STALE_MS = 30_000;

	private final ArrayDeque<String> queue = new ArrayDeque<>();
	private int more;
	private long last = Long.MIN_VALUE / 2;

	/** No tags, no angle brackets, one line, at most max chars. */
	static String clean(String s, int max) {
		if (s == null) return "";
		var t = s.replaceAll("<[^>]*>", "").replaceAll("[<>]", "").replaceAll("\\s+", " ").trim();
		return t.length() <= max ? t : t.substring(0, max).trim();
	}

	/** The chat box line for one viewer line, or null when there's nothing left of it. */
	static String line(String name, String text) {
		var n = clean(name, NAME);
		var b = clean(text, MAX);
		return n.isEmpty() || b.isEmpty() ? null : MARK + n + ": " + b + "</col>";
	}

	/** A viewer's line, sent at {@code at} (epoch ms); an old one is dropped. */
	synchronized void add(String name, String text, long at, long now) {
		var l = line(name, text);
		if (l == null || now - at > STALE_MS) return;
		if (queue.size() >= QUEUE) more++;
		else queue.add(l);
	}

	/** The next line to show now, or null: one a second, then the count of those left out. */
	synchronized String next(long now) {
		if (now - last < GAP_MS || (queue.isEmpty() && more == 0)) return null;
		last = now;
		if (!queue.isEmpty()) return queue.poll();
		var l = MARK + "+" + more + " more on Anvil</col>";
		more = 0;
		return l;
	}

	synchronized void clear() {
		queue.clear();
		more = 0;
	}
}
