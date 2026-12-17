package com.anvilreel;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Tests only: a v2 tape back into v1's {v, frames, looks}, as the site's lib/reelTape decodeTape does. Plain v1 passes through. */
final class TapeReader {
	static JsonObject read(byte[] gz) throws IOException {
		return decode(new JsonParser().parse(new String(new GZIPInputStream(new ByteArrayInputStream(gz)).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject());
	}

	static JsonObject decode(JsonObject tp) {
		if (tp.get("v").getAsInt() == 1) return tp;
		if (tp.get("v").getAsInt() != 2) throw new IllegalArgumentException("not a tape");
		int n = tp.get("n").getAsInt();
		var t = tp.getAsJsonArray("t");
		var g = tp.getAsJsonArray("g");
		var a = tp.getAsJsonArray("a");
		var h = tp.getAsJsonArray("h");
		var s = tp.getAsJsonArray("s");
		if (t.size() != n || g.size() != n || a.size() != n || h.size() != n || s.size() != n) throw new IllegalArgumentException("lengths");
		var planes = new long[n];
		int at = 0;
		for (var run : tp.getAsJsonArray("p")) {
			var r = run.getAsJsonArray();
			for (int i = 0; i < r.get(1).getAsInt(); i++) planes[at++] = r.get(0).getAsLong();
		}
		if (at != n) throw new IllegalArgumentException("planes");
		var ui = new JsonObject[n];
		for (var e : tp.getAsJsonObject("u").entrySet()) {
			var col = e.getValue().getAsJsonArray();
			var idx = col.get(0).getAsJsonArray();
			var vals = col.get(1).isJsonArray() ? col.get(1).getAsJsonArray() : join(col.get(1).getAsJsonObject());
			if (vals.size() != idx.size()) throw new IllegalArgumentException("column " + e.getKey());
			int i = -1;
			for (int j = 0; j < idx.size(); j++) {
				int d = idx.get(j).getAsInt();
				if (j == 0 ? d < 0 : d < 1) throw new IllegalArgumentException("index");
				i = j == 0 ? d : i + d;
				if (ui[i] == null) ui[i] = new JsonObject();
				ui[i].add(e.getKey(), vals.get(j));
			}
		}
		var frames = new JsonArray();
		long ms = 0, gc = 0;
		for (int i = 0; i < n; i++) {
			ms = i == 0 ? t.get(0).getAsLong() : ms + t.get(i).getAsLong();
			gc = i == 0 ? g.get(0).getAsLong() : gc + g.get(i).getAsLong();
			var f = new JsonArray();
			f.add(ms);
			f.add(planes[i]);
			f.add(a.get(i));
			f.add(h.get(i));
			f.add(s.get(i));
			f.add(ui[i] == null ? JsonNull.INSTANCE : ui[i]);
			f.add(gc);
			frames.add(f);
		}
		var o = new JsonObject();
		o.addProperty("v", 1);
		o.add("frames", frames);
		if (tp.has("looks")) o.add("looks", tp.get("looks"));
		return o;
	}

	static JsonArray join(JsonObject o) {
		var c = o.getAsJsonArray("c");
		var m = o.getAsJsonArray("m");
		var tt = o.getAsJsonArray("t");
		var f = o.getAsJsonArray("f");
		var d = o.getAsJsonArray("d");
		var pos = new int[14];
		var out = new JsonArray();
		int r = 0;
		for (var cnt : c) {
			var l = new JsonArray();
			l.add(2);
			long last = 0;
			for (int j = 0; j < cnt.getAsInt(); j++, r++) {
				long time = j == 0 ? tt.get(r).getAsLong() : last + tt.get(r).getAsLong();
				last = time;
				int mask = m.get(r).getAsInt();
				l.add(mask);
				l.add(time);
				l.add(f.get(r));
				for (int k = 0; k < 14; k++) if ((mask & 1 << k) != 0) l.add(d.get(k).getAsJsonArray().get(pos[k]++));
			}
			out.add(l);
		}
		if (r != m.size()) throw new IllegalArgumentException("mv records");
		return out;
	}
}
