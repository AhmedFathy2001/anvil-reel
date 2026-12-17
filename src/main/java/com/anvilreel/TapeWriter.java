package com.anvilreel;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;

/**
 * The tape container v2 (the site's lib/reelTape, which decodes it): the same frames as v1, grouped by
 * field so like values sit together and gzip far better. Frames go in one at a time ({@link #add}: a
 * few appends each, on the upload thread), the JSON and gzip once at the end ({@link #gzip}).
 *
 * Frames are [ms, plane, actors, hits, shots, ui, gameCycle]. The container: t and g as first-then-gaps,
 * p as [plane, frames] runs, a/h/s one list per frame, and u one column per HUD field ([index gaps,
 * values]), mv split into number columns (c, m, t, f, d[14]).
 */
class TapeWriter {
	/**
	 * The container's format version, in every chunk and live batch (each stands alone). Raised only for a change the
	 * site's decoder for this one can't read; new data goes in new optional fields instead (the site's FORMAT.md).
	 */
	static final int V = 2;
	static final int RL_MAX = 16;
	int n;
	long lastT, lastG;
	final List<Long> t = new ArrayList<>(), g = new ArrayList<>();
	final List<long[]> p = new ArrayList<>();
	final List<Object> a = new ArrayList<>(), h = new ArrayList<>(), s = new ArrayList<>();
	/** field → [last index, index gaps, values]. */
	final Map<String, Object[]> u = new LinkedHashMap<>();
	/** mv split as it comes: c, m, t, f, then d[0..13]. */
	final List<List<Long>> mv = new ArrayList<>();
	final List<Long> mvIdx = new ArrayList<>();
	int mvLast = -1;
	boolean mvPlain;
	final List<Object> mvVals = new ArrayList<>();

	TapeWriter() { for (int i = 0; i < 18; i++) mv.add(new ArrayList<>()); }

	void add(Object[] f) {
		long ms = num(f[0]), gc = f.length > 6 && f[6] instanceof Number ? num(f[6]) : 0;
		t.add(n == 0 ? ms : ms - lastT);
		g.add(n == 0 ? gc : gc - lastG);
		lastT = ms;
		lastG = gc;
		long plane = f[1] instanceof Number ? num(f[1]) : 0;
		var run = p.isEmpty() ? null : p.get(p.size() - 1);
		if (run != null && run[0] == plane) run[1]++;
		else p.add(new long[]{plane, 1});
		a.add(f[2] == null ? List.of() : f[2]);
		h.add(f[3] == null ? List.of() : f[3]);
		s.add(f[4] == null ? List.of() : f[4]);
		if (f.length > 5 && f[5] instanceof Map) for (var e : ((Map<?, ?>) f[5]).entrySet()) {
			var k = (String) e.getKey();
			if ("mv".equals(k)) {
				// Its slot in the column order (the reference writer keeps first-seen order).
				u.putIfAbsent(k, null);
				mv(e.getValue());
			} else {
				var col = u.computeIfAbsent(k, x -> new Object[]{-1, new ArrayList<Long>(), new ArrayList<>()});
				// The site refuses a chunk naming settings on more than RL_MAX frames: past that the last one named takes the newest value.
				var vals = (List<Object>) col[2];
				if ("rl".equals(k) && vals.size() >= RL_MAX) {
					vals.set(vals.size() - 1, e.getValue());
					continue;
				}
				int last = (int) col[0];
				((List<Long>) col[1]).add((long) (last < 0 ? n : n - last));
				((List<Object>) col[2]).add(e.getValue());
				col[0] = n;
			}
		}
		n++;
	}

	/** One tick's mouse and camera list, [2, mask, time, f, deltas..., ...], into the columns; anything else keeps mv plain. */
	void mv(Object v) {
		mvIdx.add((long) (mvLast < 0 ? n : n - mvLast));
		mvLast = n;
		mvVals.add(v);
		if (mvPlain) return;
		var l = asLongs(v);
		if (l == null || l.length == 0 || l[0] != 2) {
			mvPlain = true;
			return;
		}
		int i = 1, count = 0;
		long lastTime = 0;
		var c = mv.get(0);
		while (i < l.length) {
			if (i + 3 > l.length) { mvPlain = true; return; }
			long m = l[i], time = l[i + 1];
			if (m < 0 || m >= 1 << 14 || (m & 1 << 8) != 0) { mvPlain = true; return; }
			mv.get(1).add(m);
			mv.get(2).add(count == 0 ? time : time - lastTime);
			mv.get(3).add(l[i + 2]);
			lastTime = time;
			i += 3;
			for (int k = 0; k < 14; k++) if ((m & 1 << k) != 0) {
				if (i >= l.length) { mvPlain = true; return; }
				mv.get(4 + k).add(l[i++]);
			}
			count++;
		}
		c.add((long) count);
	}

	static long[] asLongs(Object v) {
		if (v instanceof int[]) return Arrays.stream((int[]) v).asLongStream().toArray();
		if (!(v instanceof List)) return null;
		var l = (List<?>) v;
		var o = new long[l.size()];
		for (int i = 0; i < o.length; i++) {
			if (!(l.get(i) instanceof Number)) return null;
			var x = (Number) l.get(i);
			if (x.doubleValue() != x.longValue()) return null;
			o[i] = x.longValue();
		}
		return o;
	}

	static long num(Object o) { return ((Number) o).longValue(); }

	/** The container, as JSON's tree. */
	Map<String, Object> tape(Map<String, ?> looks) {
		var cols = new LinkedHashMap<String, Object>();
		u.forEach((k, col) -> cols.put(k, col != null ? new Object[]{col[1], col[2]} : new Object[]{mvIdx, mvPlain ? mvVals : split()}));
		var o = new LinkedHashMap<String, Object>();
		o.put("v", V);
		o.put("n", n);
		o.put("t", t);
		o.put("g", g);
		o.put("p", p);
		o.put("a", a);
		o.put("h", h);
		o.put("s", s);
		o.put("u", cols);
		if (looks != null) o.put("looks", looks);
		return o;
	}

	Map<String, Object> split() {
		var sp = new LinkedHashMap<String, Object>();
		sp.put("c", mv.get(0));
		sp.put("m", mv.get(1));
		sp.put("t", mv.get(2));
		sp.put("f", mv.get(3));
		sp.put("d", mv.subList(4, 18));
		return sp;
	}

	/** The container's JSON, as the site's reference writer (JSON.stringify) would write it: no HTML escaping. */
	String json(Gson gson, Map<String, ?> looks) { return gson.newBuilder().disableHtmlEscaping().create().toJson(tape(looks)); }

	/** The container gzipped (JDK gzip), null with no frames. */
	byte[] gzip(Gson gson, Map<String, ?> looks) throws IOException {
		if (n == 0) return null;
		var out = new ByteArrayOutputStream();
		try (var z = new OutputStreamWriter(new GZIPOutputStream(out), StandardCharsets.UTF_8)) { z.write(json(gson, looks)); }
		return out.toByteArray();
	}

	// ---- References: what goes up once, not in every chunk ----

	static String sha256(byte[] b) {
		try {
			var d = MessageDigest.getInstance("SHA-256").digest(b);
			var sb = new StringBuilder();
			for (var x : d) sb.append(String.format("%02x", x));
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** An image's hash, as the site checks it: width and height, then each pixel's ARGB, all 4-byte big-endian. */
	static String imageHash(int w, int h, int[] argb) {
		var b = java.nio.ByteBuffer.allocate(8 + argb.length * 4);
		b.putInt(w).putInt(h);
		for (int x : argb) b.putInt(x);
		return sha256(b.array());
	}

	/** A string map as JSON, byte for byte the same every time (the rl value whose hash the tape names). */
	static byte[] json(SortedMap<String, String> m) {
		var sb = new StringBuilder("{");
		for (var e : m.entrySet()) {
			if (sb.length() > 1) sb.append(',');
			quote(sb, e.getKey()).append(':');
			quote(sb, e.getValue());
		}
		return sb.append('}').toString().getBytes(StandardCharsets.UTF_8);
	}

	static StringBuilder quote(StringBuilder sb, String s) {
		sb.append('"');
		for (char ch : s.toCharArray()) {
			if (ch == '"' || ch == '\\') sb.append('\\').append(ch);
			else if (ch == '\n') sb.append("\\n");
			else if (ch == '\r') sb.append("\\r");
			else if (ch == '\t') sb.append("\\t");
			else if (ch == '\b') sb.append("\\b");
			else if (ch == '\f') sb.append("\\f");
			else if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
			else sb.append(ch);
		}
		return sb.append('"');
	}
}
