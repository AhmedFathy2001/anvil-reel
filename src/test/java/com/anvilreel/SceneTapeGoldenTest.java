package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.junit.Test;

/**
 * The same play (TapeRig: a ToA party, a 99-player CoX, a timer ticking in each interface, interfaces opening and
 * closing, clicks) recorded by SceneTapeRef (the recorder before the cost work) and by SceneTape: their cuts must say
 * the same. Everything but the interface is compared exactly (the camera's timing in mv comes from System.nanoTime, so
 * it is zeroed). The interface: SceneTape walks it at most every 50 ms between clicks and the tick takes the frame's
 * last walk, so each interface state it records must be one the old recorder had at most 150 ms before.
 */
public class SceneTapeGoldenTest {
	@Test public void aToaPartyRecordsTheSame() throws Exception { same(8, 12, 4, 3); }

	@Test public void aCoxOf99RecordsTheSame() throws Exception { same(99, 25, 25, 25); }

	static void same(int players, int npcs, int hits, int shots) throws Exception {
		var was = record(new SceneTapeRef(), players, npcs, hits, shots);
		var now = record(new SceneTape(), players, npcs, hits, shots);
		assertEquals(was.size(), now.size());
		for (int i = 0; i < was.size(); i++) compare(was.get(i), now.get(i));
	}

	static List<JsonObject> record(Object t, int players, int npcs, int hits, int shots) throws Exception {
		var rig = new TapeRig(players, npcs, 15, 40, 3000);
		t.getClass().getDeclaredField("live").setBoolean(t, true);
		for (var o : rig.locs) TapeRig.on(t, "loc", o, 10);
		var gson = new Gson();
		long now = 1_000_000;
		var out = new ArrayList<JsonObject>();
		for (int i = 1; i <= 160; i++) {
			rig.now = now;
			rig.events(t, hits, shots);
			if (i % 40 == 0) rig.roots[i / 40 % rig.roots.length] = TapeRig.group(2000 + i, 40);
			for (int f = 0; f < 30; f++) {
				rig.frameState(f % 10 < 7);
				now += 20;
				for (var p : rig.shots) TapeRig.on(t, "shot", p, rig.me.proxy);
				TapeRig.on(t, "frame", rig.client, now);
			}
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
			if (i % 75 == 0) out.add(json((byte[]) TapeRig.on(t, "cut", now - 12_000, now, gson, true)));
			if (i % 50 == 0) out.add(json((byte[]) TapeRig.on(t, "cut", now - 1_200, now, gson, false)));
		}
		return out;
	}

	static JsonObject json(byte[] gz) throws Exception {
		return TapeReader.read(gz);
	}

	static boolean ui(String k) { return k.equals("wo") || k.equals("sl") || k.equals("pin") || k.equals("wf") || k.matches("w\\d+"); }

	static JsonObject d(JsonArray f) { return f.size() > 5 && f.get(5).isJsonObject() ? f.get(5).getAsJsonObject() : null; }

	static void compare(JsonObject was, JsonObject now) {
		assertEquals(was.get("looks"), now.get("looks"));
		var a = was.getAsJsonArray("frames");
		var b = now.getAsJsonArray("frames");
		assertEquals(a.size(), b.size());
		for (int i = 0; i < a.size(); i++) {
			var x = a.get(i).getAsJsonArray();
			var y = b.get(i).getAsJsonArray();
			assertEquals(x.size(), y.size());
			for (int k = 0; k < x.size(); k++) if (k != 5) assertEquals("frame " + i + " element " + k, x.get(k), y.get(k));
			assertEquals("frame " + i + " state", rest(d(x)), rest(d(y)));
		}
		var old = timeline(a);
		var nu = timeline(b);
		assertTrue(nu.size() > 0);
		for (var e : nu) {
			long t = (long) e[0];
			// The cut's first 150 ms: what the old recorder had before it is outside the cut.
			boolean ok = t - (long) old.get(0)[0] < 150;
			for (int j = 0; j < old.size() && !ok; j++) {
				long u = (long) old.get(j)[0];
				boolean last = j + 1 == old.size() || (long) old.get(j + 1)[0] > t - 150;
				if (u <= t && (u > t - 150 || last && u <= t - 150)) ok = old.get(j)[1].equals(e[1]);
			}
			if (!ok) {
				var sb = new StringBuilder();
				for (var o : old) if ((long) o[0] > t - 1300 && (long) o[0] <= t + 100) sb.append(" old@").append(o[0]).append(clk(o[1]));
				for (var o : nu) if ((long) o[0] > t - 1300 && (long) o[0] <= t + 100) sb.append(" new@").append(o[0]).append(clk(o[1]));
				for (int q = 0; q < 3; q++) { var dd = d(a.get(q).getAsJsonArray()); sb.append(" A").append(q).append(dd == null ? "null" : dd.keySet() + (dd.has("wf") ? "wf" + dd.getAsJsonArray("wf").size() : "")); }
				for (int q = 0; q < 3; q++) { var dd = d(b.get(q).getAsJsonArray()); sb.append(" B").append(q).append(dd == null ? "null" : dd.keySet() + (dd.has("wf") ? "wf" + dd.getAsJsonArray("wf").size() : "")); }
				fail("interface at " + t + clk(e[1]) + " never seen by the old recorder within 150 ms:" + sb);
			}
		}
	}

	/** A frame's state less the interface, mv's clock zeroed. */
	static JsonObject rest(JsonObject d) {
		var o = new JsonObject();
		if (d == null) return o;
		// brb (Be right back) is newer than the old recorder: left out.
		for (var e : d.entrySet()) if (!ui(e.getKey()) && !e.getKey().equals("brb")) o.add(e.getKey(), e.getValue().deepCopy());
		// Tape v2 names the settings and info box images by hash (TapeWriterTest checks those), and vb is newer: left out.
		// Newer still: slot numbers, prices, the tick, ground items' timers and ownership (gi keeps the old 5 of each 9), absolute xp, raw run energy,
		// the hovered item, the in-party flag and ToB party names; the party and instance hashes and boss phases; game state steps,
		// animation 11700's loads, NPC deaths and Agility's gates.
		for (var k : List.of("rl", "ibi", "vb", "ic", "ec", "gip", "tk", "dr", "sc", "xa", "re", "hi", "py", "tp", "tz", "grp", "ph", "gsn", "pan", "ad", "agq")) o.remove(k);
		if (o.has("gi")) {
			var gi = o.getAsJsonArray("gi");
			var old = new JsonArray();
			for (int i = 0; i < gi.size(); i++) if (i % 9 < 5) old.add(gi.get(i));
			o.add("gi", old);
		}
		if (o.has("ib")) for (var r : o.getAsJsonArray("ib")) if (r.getAsJsonArray().size() > 3) r.getAsJsonArray().set(3, new JsonPrimitive(""));
		// So are the hub plugins' settings the recorder sends now.
		if (o.has("rl")) for (var k : List.of("worldhider", "BetterNpcHighlight", "targettruetile", "vanguards", "tilepacks", "tilePacks", "CustomizableXPDrops", "chatfade", "prayermarkers")) o.getAsJsonObject("rl").remove(k);
		if (o.has("mv")) {
			var mv = o.getAsJsonArray("mv");
			for (int i = 1; i < mv.size(); ) {
				int m = mv.get(i).getAsInt();
				mv.set(i + 1, new JsonPrimitive(0));
				mv.set(i + 2, new JsonPrimitive(0));
				i += 3 + Integer.bitCount(m);
			}
		}
		return o;
	}

	/** The interface as it stood after each walk recorded: [time, {key: value}], closed ones left out. */
	static List<Object[]> timeline(JsonArray frames) {
		var s = new HashMap<String, JsonElement>();
		var out = new ArrayList<Object[]>();
		long prev = -1;
		for (var fe : frames) {
			var f = fe.getAsJsonArray();
			long t = f.get(0).getAsLong();
			var d = d(f);
			if (d != null && d.has("wf") && prev >= 0) for (var w : d.getAsJsonArray("wf")) {
				var e = w.getAsJsonArray();
				for (var kv : e.get(1).getAsJsonObject().entrySet()) {
					var k = kv.getKey();
					var v = kv.getValue();
					if (k.equals("wo") || k.equals("pin")) s.put(k, v);
					else {
						var p = v.getAsJsonArray();
						int head = p.get(0).getAsInt(), tail = p.get(1).getAsInt();
						var o = s.containsKey(k) ? s.get(k).getAsJsonArray() : new JsonArray();
						var n = new JsonArray();
						for (int i = 0; i < head; i++) n.add(o.get(i));
						n.addAll(p.get(2).getAsJsonArray());
						for (int i = o.size() - tail; i < o.size(); i++) n.add(o.get(i));
						s.put(k, n);
					}
				}
				out.add(new Object[]{prev + e.get(0).getAsLong(), shown(s)});
			}
			if (d != null) for (var kv : d.entrySet()) if (ui(kv.getKey()) && !kv.getKey().equals("wf")) s.put(kv.getKey(), kv.getValue());
			out.add(new Object[]{t, shown(s)});
			prev = t;
		}
		return out;
	}

	static String clk(Object s) { var m = java.util.regex.Pattern.compile("Time \\d+").matcher(s.toString()); var b = new StringBuilder("["); while (m.find()) b.append(m.group()).append(','); return b + "]" + s.toString().length(); }

	static Map<String, JsonElement> shown(Map<String, JsonElement> s) {
		var m = new HashMap<String, JsonElement>();
		s.forEach((k, v) -> { if (!(v.isJsonArray() && v.getAsJsonArray().size() == 0)) m.put(k, v); });
		return m;
	}
}
