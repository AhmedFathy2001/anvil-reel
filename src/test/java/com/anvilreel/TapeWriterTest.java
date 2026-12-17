package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.Test;

/** Tape v2: the writer against the site's own (synthetic chunks), mv's columns, and settings and images by hash. */
public class TapeWriterTest {
	final Gson gson = new Gson();

	static JsonObject gunzip(byte[] gz) throws IOException {
		return new JsonParser().parse(new String(new GZIPInputStream(new ByteArrayInputStream(gz)).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
	}

	/** A v1 chunk's frames as the recorder holds them: numbers for ms, plane and cycle, a map for the HUD, mv as a number list. */
	static List<Object[]> frames(JsonObject v1) {
		var out = new ArrayList<Object[]>();
		for (var el : v1.getAsJsonArray("frames")) {
			var f = el.getAsJsonArray();
			Map<String, Object> ui = null;
			if (f.size() > 5 && f.get(5).isJsonObject()) {
				ui = new LinkedHashMap<>();
				for (var e : f.get(5).getAsJsonObject().entrySet()) {
					if ("mv".equals(e.getKey()) && e.getValue().isJsonArray()) {
						var l = new ArrayList<Long>();
						for (var x : e.getValue().getAsJsonArray()) l.add(x.getAsLong());
						ui.put("mv", l);
					} else ui.put(e.getKey(), e.getValue());
				}
			}
			out.add(new Object[]{f.get(0).getAsLong(), f.get(1).getAsLong(), f.get(2), f.get(3), f.get(4), ui, f.size() > 6 ? f.get(6).getAsLong() : 0L});
		}
		return out;
	}

	/** JSON.parse's key order: array-index keys first, ascending, then the rest as written (the fixtures' old int-hash image keys are such keys; a real sha256 key never is). */
	static JsonElement jsOrder(JsonElement e) {
		if (e.isJsonArray()) {
			var a = new JsonArray();
			for (var x : e.getAsJsonArray()) a.add(jsOrder(x));
			return a;
		}
		if (!e.isJsonObject()) return e;
		var idx = new TreeMap<Long, String>();
		var rest = new ArrayList<String>();
		for (var k : e.getAsJsonObject().keySet()) {
			if (k.matches("0|[1-9]\\d{0,9}") && Long.parseLong(k) < 4294967295L) idx.put(Long.parseLong(k), k);
			else rest.add(k);
		}
		var o = new JsonObject();
		for (var k : idx.values()) o.add(k, jsOrder(e.getAsJsonObject().get(k)));
		for (var k : rest) o.add(k, jsOrder(e.getAsJsonObject().get(k)));
		return o;
	}

	/** v1 frames as v2 decodes them: 7 parts each, ui null when none. */
	static JsonArray norm(JsonArray fs) {
		var o = new JsonArray();
		for (var el : fs) {
			var f = el.getAsJsonArray().deepCopy();
			while (f.size() < 7) f.add(f.size() == 6 ? new JsonPrimitive(0) : JsonNull.INSTANCE);
			o.add(f);
		}
		return o;
	}

	/**
	 * Synthetic v1 chunks (tape-v1/, recorded from TapeRig's made-up players and NPCs, no real play) written as v2: byte for
	 * byte what the site's own writer makes of them (lib/reelTape encodeTape with split mv, JSON.stringify: sha256 and length
	 * in tape-v2-golden.txt), read back to the same frames, and smaller.
	 */
	@Test public void syntheticChunksMatchTheSiteWriter() throws Exception {
		var golden = golden(getClass().getResourceAsStream("tape-v2-golden.txt"));
		assertFalse(golden.isEmpty());
		var chunks = new LinkedHashMap<String, byte[]>();
		for (var name : golden.keySet()) try (var in = getClass().getResourceAsStream("tape-v1/" + name)) {
			assertNotNull(name, in);
			chunks.put(name, in.readAllBytes());
		}
		roundTrips("synthetic", chunks, golden);
	}

	static Map<String, String> golden(InputStream in) throws IOException {
		var golden = new LinkedHashMap<String, String>();
		try (in) {
			for (var l : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) if (!l.isBlank()) { var x = l.split(" "); golden.put(x[0], x[1] + " " + x[2]); }
		}
		return golden;
	}

	/** Each v1 chunk written as v2 matches the site's writer (golden: name -> "sha256 length"), reads back the same, and the lot shrinks. */
	static void roundTrips(String label, Map<String, byte[]> chunks, Map<String, String> golden) throws Exception {
		var gson = new Gson();
		assertEquals(chunks.size(), golden.size());
		long v1Bytes = 0, v2Bytes = 0, leanBytes = 0, ns = 0, ticks = 0, spanMs = 0;
		var sample = Paths.get("build", "tape-v2");
		Files.createDirectories(sample);
		for (var c : chunks.entrySet()) {
			var name = c.getKey();
			var gz1 = c.getValue();
			var v1 = jsOrder(gunzip(gz1)).getAsJsonObject();
			var fs = frames(v1);
			Map<String, Object> looks = new LinkedHashMap<>();
			if (v1.has("looks")) v1.getAsJsonObject("looks").entrySet().forEach(e -> looks.put(e.getKey(), e.getValue()));
			long t0 = System.nanoTime();
			var w = new TapeWriter();
			for (var f : fs) w.add(f);
			var gz2 = w.gzip(gson, looks);
			ns += System.nanoTime() - t0;
			// Byte for byte the site's reference writer (lib/reelTape encodeTape, JSON.stringify): sha256 and length of its JSON.
			var json = w.json(gson, looks).getBytes(StandardCharsets.UTF_8);
			if (!golden.get(name).equals(TapeWriter.sha256(json) + " " + json.length)) Files.write(sample.resolve(name + ".mismatch.json"), json);
			assertEquals(name + " matches encodeTape", golden.get(name), TapeWriter.sha256(json) + " " + json.length);
			var back = TapeReader.decode(gunzip(gz2));
			assertEquals(name + " frames", norm(v1.getAsJsonArray("frames")), back.getAsJsonArray("frames"));
			assertEquals(name + " looks", v1.get("looks"), back.get("looks"));
			// mv went split, not plain: the recorder's own shape.
			assertTrue(gunzip(gz2).getAsJsonObject("u").getAsJsonArray("mv") == null || gunzip(gz2).getAsJsonObject("u").getAsJsonArray("mv").get(1).isJsonObject());
			// As the recorder now sends it: rl and the info box images by reference.
			var lw = new TapeWriter();
			var shown = new HashSet<String>();
			for (var f : fs) if (f[5] instanceof Map && ((Map<?, ?>) f[5]).get("ib") instanceof JsonArray) for (var b : (JsonArray) ((Map<?, ?>) f[5]).get("ib")) if (b.isJsonArray() && b.getAsJsonArray().size() > 3) shown.add(b.getAsJsonArray().get(3).getAsString());
			for (var f : fs) lw.add(lean(f, shown));
			var gz3 = lw.gzip(gson, looks);
			v1Bytes += gz1.length;
			v2Bytes += gz2.length;
			leanBytes += gz3.length;
			ticks += fs.size();
			spanMs += (long) fs.get(fs.size() - 1)[0] - (long) fs.get(0)[0] + 600;
			if (name.compareTo("0003") < 0) Files.write(sample.resolve(label + "-" + name), gz3);
		}
		double h = spanMs / 3_600_000.0;
		System.out.printf("%s: %d chunks, %d ticks, %.2f h | v1 %.1f MB (%.1f MB/h, %.1f kbps) | v2 %.1f MB (%.1f MB/h) | v2 + refs %.1f MB (%.1f MB/h, %.1f kbps) | encode %.2f ms/chunk, %.3f ms/tick%n",
			label, chunks.size(), ticks, h, v1Bytes / 1e6, v1Bytes / 1e6 / h, v1Bytes * 8 / 1e3 / (spanMs / 1e3), v2Bytes / 1e6, v2Bytes / 1e6 / h, leanBytes / 1e6, leanBytes / 1e6 / h,
			leanBytes * 8 / 1e3 / (spanMs / 1e3), ns / 1e6 / chunks.size(), ns / 1e6 / ticks);
		assertTrue("v2 smaller than v1", v2Bytes < v1Bytes);
	}

	/** A v1 frame as SceneTape now records it: rl as {"$rl": hash}, ibi as {"$img": hash} per box, the boxes naming that hash. */
	static Object[] lean(Object[] f, Set<String> shown) {
		if (!(f[5] instanceof Map)) return f;
		var ui = new LinkedHashMap<String, Object>((Map<String, Object>) f[5]);
		if (ui.containsKey("rl")) ui.put("rl", Map.of("$rl", TapeWriter.sha256(ui.get("rl").toString().getBytes(StandardCharsets.UTF_8))));
		if (ui.get("ibi") instanceof JsonObject) {
			var refs = new TreeMap<String, Object>();
			for (var e : ((JsonObject) ui.get("ibi")).entrySet()) {
				if (!shown.contains(e.getKey())) continue;
				var h = TapeWriter.sha256(e.getValue().toString().getBytes(StandardCharsets.UTF_8));
				refs.put(e.getKey(), Map.of("$img", h));
			}
			if (refs.isEmpty()) ui.remove("ibi");
			else ui.put("ibi", refs);
		}
		var o = f.clone();
		o[5] = ui;
		return o;
	}

	@Test public void mvSplitsIntoColumnsAndBack() throws Exception {
		var w = new TapeWriter();
		// [2, mask, time, f, deltas...]: one record with yaw and mouse x, then one with pitch only.
		w.add(new Object[]{1_000L, 0, List.of(), List.of(), List.of(), Map.of("mv", List.of(2, 1 | 1 << 6, 5, 16, 30, -4, 1 << 1, 9, 17, 2)), 100});
		w.add(new Object[]{1_600L, 1, List.of(), List.of(), List.of(), null, 130});
		w.add(new Object[]{2_200L, 1, List.of(), List.of(), List.of(), Map.of("mv", List.of(2), "inv", new int[]{4151, 1}), 160});
		var tape = gunzip(w.gzip(gson, null));
		var mv = tape.getAsJsonObject("u").getAsJsonArray("mv");
		assertEquals("[0,2]", mv.get(0).toString());
		var sp = mv.get(1).getAsJsonObject();
		assertEquals("[2,0]", sp.get("c").toString());
		assertEquals("[5,4]", sp.get("t").toString());
		assertEquals("[[0,1],[1,2]]", tape.get("p").toString());
		assertEquals("[1000,600,600]", tape.get("t").toString());
		var back = TapeReader.decode(tape).getAsJsonArray("frames");
		assertEquals("[2,65,5,16,30,-4,2,9,17,2]", back.get(0).getAsJsonArray().get(5).getAsJsonObject().get("mv").toString());
		assertTrue(back.get(1).getAsJsonArray().get(5).isJsonNull());
		assertEquals("[2]", back.get(2).getAsJsonArray().get(5).getAsJsonObject().get("mv").toString());
		assertEquals(160, back.get(2).getAsJsonArray().get(6).getAsInt());
	}

	@Test public void settingsAndImagesGoByHashAndTheBytesMatchIt() throws Exception {
		var t = new SceneTape();
		var rl = new TreeMap<String, String>(Map.of("worldhider", "on", "gpu", "on", "q\"uote", "a\\b"));
		var ref = t.rlRef(rl);
		var h = ref.get("$rl");
		var bytes = t.asset("rl", h);
		assertEquals(h, TapeWriter.sha256(bytes));
		assertEquals(new JsonParser().parse(gson.toJson(rl)), new JsonParser().parse(new String(bytes, StandardCharsets.UTF_8)));
		// The same settings object again: the same reference, nothing hashed again.
		assertSame(ref, t.rlRef(rl));
		assertNull(t.asset("img", h));
		// An image's hash: width, height, then ARGB, all big-endian.
		var b = java.nio.ByteBuffer.allocate(12).putInt(1).putInt(1).putInt(0xff102030).array();
		assertEquals(TapeWriter.sha256(b), TapeWriter.imageHash(1, 1, new int[]{0xff102030}));
	}
}
