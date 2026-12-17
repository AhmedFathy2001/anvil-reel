package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import net.runelite.api.ChatMessageType;
import net.runelite.client.util.Filepath;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** Recordings kept on this PC when not signed in: written whole, kept under the cap and 14 days, resumed after a crash, as private as an upload. */
public class LocalTapesTest {
	@Rule public TemporaryFolder tmp = new TemporaryFolder();
	static final long DAY = 86_400_000L, NOW = 1_800_000_000_000L;

	LocalTapes store(long cap) { return new LocalTapes(Filepath.Unchecked.getRooted(tmp.getRoot().toPath()).join("pending"), cap); }

	static byte[] bytes(int n) { var b = new byte[n]; Arrays.fill(b, (byte) 7); return b; }

	boolean write(LocalTapes s, long at, int seq, boolean last, long to, int n) {
		return s.write(at, seq, last, "toa", to - 45_000, to, "Zezima", "123", bytes(n), Map.of("a".repeat(64), new byte[]{1}), Map.of("b".repeat(64), new byte[]{2}), NOW);
	}

	@Test public void writesChunksWithTheirSessionTokenAndAssetsOncePerSession() throws Exception {
		var s = store(1 << 30);
		long at = NOW - 100_000;
		assertTrue(write(s, at, 0, false, at + 45_000, 100));
		assertTrue(write(s, at, 1, true, at + 90_000, 100));
		var all = s.chunks();
		assertEquals(2, all.size());
		assertEquals("s" + at + ".0.0.toa", all.get(0).token(false));
		assertEquals("s" + at + ".1.1.toa", all.get(1).token(false));
		assertArrayEquals(bytes(100), LocalTapes.read(all.get(0).file));
		assertArrayEquals(new byte[]{1}, s.asset(at, "img", "a".repeat(64)));
		assertArrayEquals(new byte[]{2}, s.asset(at, "rl", "b".repeat(64)));
		assertNull(s.asset(at, "img", "../../etc/passwd"));
		assertArrayEquals(new String[]{"Zezima", "123"}, s.who(at));
		// One image file and one settings file however many chunks name them.
		try (var f = Files.list(tmp.getRoot().toPath().resolve("pending/s" + at))) {
			assertEquals(5, f.count());
		}
		assertEquals(90_000 / 3_600_000.0, s.hours(), 1e-9);
	}

	@Test public void overTheCapTheOldestChunksGoFirstAndAnEmptiedSessionGoesWhole() {
		var s = store(1 << 30);
		long a = NOW - 3 * 3_600_000, b = NOW - 3_600_000;
		for (int i = 0; i < 3; i++) write(s, a, i, i == 2, a + (i + 1) * 45_000, 1000);
		for (int i = 0; i < 3; i++) write(s, b, i, false, b + (i + 1) * 45_000, 1000);
		s.capBytes = 3_500;
		s.evict(NOW);
		var left = s.chunks();
		assertTrue(s.bytes() <= 3_500);
		assertTrue(left.stream().allMatch(c -> c.recAt == b));
		assertEquals(List.of(b), s.sessions());
	}

	@Test public void past14DaysAChunkGoesEvenUnderTheCap() {
		var s = store(1 << 30);
		long old = NOW - 15 * DAY, fresh = NOW - DAY;
		write(s, old, 0, true, old + 45_000, 10);
		write(s, fresh, 0, true, fresh + 45_000, 10);
		s.evict(NOW);
		assertEquals(List.of(fresh), s.sessions());
	}

	@Test public void aFullDiskStopsTheWriteRatherThanFailingQuietly() throws Exception {
		var s = store(1 << 30);
		// The pending folder is a file: nothing can be written under it.
		Files.write(tmp.getRoot().toPath().resolve("pending"), new byte[]{0});
		assertFalse(write(s, NOW, 0, false, NOW, 10));
	}

	@Test public void afterACrashHalfWrittenFilesGoAndTheRestResumesWithItsLastHeldChunkAsLast() throws Exception {
		var s = store(1 << 30);
		long at = NOW - 200_000;
		write(s, at, 0, false, at + 45_000, 50);
		write(s, at, 1, false, at + 90_000, 50);
		// The client died mid-write of chunk 2 (and never sent a last one).
		var half = tmp.getRoot().toPath().resolve("pending/s" + at + "/2.0.toa_" + (at + 90_001) + "_" + (at + 135_000) + ".tape.part");
		Files.write(half, bytes(5));
		// A new start: a fresh store over the same folder.
		var again = store(1 << 30);
		var all = again.chunks();
		assertFalse(Files.exists(half));
		assertEquals(2, all.size());
		assertFalse(LocalTapes.lastHeld(all, all.get(0)));
		assertTrue(LocalTapes.lastHeld(all, all.get(1)));
		assertEquals("s" + at + ".1.1.toa", all.get(1).token(LocalTapes.lastHeld(all, all.get(1))));
		// Uploaded one by one, each deleted once taken: what is left is what wasn't.
		all.get(0).file.deleteIfExists();
		assertEquals(1, again.chunks().size());
		again.deleteAll();
		assertEquals(0, again.bytes());
	}

	@Test public void aChunkOnThisPcIsAsPrivateAsAnUpload() throws Exception {
		var rig = new TapeRig(8, 12, 15, 40, 3000);
		var t = new SceneTape();
		var gson = new Gson();
		long now = 1_000_000;
		for (int i = 1; i <= 30; i++) {
			rig.now = now;
			if (i == 5) {
				t.chat(ChatMessageType.PUBLICCHAT, "Bob", "public hello");
				t.chat(ChatMessageType.PRIVATECHAT, "Alice Secret", "meet me at the bank");
				t.chat(ChatMessageType.PRIVATECHATOUT, "Alice Secret", "on my way");
				t.chat(ChatMessageType.MODPRIVATECHAT, "Mod Ash", "a mod whisper");
			}
			if (i == 20) {
				t.brb(true);
				t.chat(ChatMessageType.PUBLICCHAT, "Bob", "said while hidden");
			}
			for (int f = 0; f < 30; f++) {
				rig.frameState(true);
				now += 20;
				TapeRig.on(t, "frame", rig.client, now);
			}
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var a = t.assets();
		var s = store(1 << 30);
		assertTrue(s.write(NOW, 0, true, "", NOW - 30_000, NOW, "Zezima", "123", t.cut(now - 30_000, now, gson, true), a.get(0), a.get(1), NOW));
		var json = TapeReader.read(LocalTapes.read(s.chunks().get(0).file)).toString();
		assertTrue(json, json.contains("public hello"));
		for (var leak : List.of("Alice", "meet me", "on my way", "Mod Ash", "a mod whisper", "said while hidden")) assertFalse(leak, json.contains(leak));
		// Nothing written in the folder says it either (assets included).
		try (var w = Files.walk(tmp.getRoot().toPath())) {
			for (var p : (Iterable<Path>) w::iterator) if (Files.isRegularFile(p)) {
				var raw = new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1);
				assertFalse(p.toString(), raw.contains("Alice"));
			}
		}
	}

	@Test public void exportsARecordingAsOneStoredZipOfItsOwnFilesOnly() throws Exception {
		var s = store(1 << 30);
		long at = NOW - 100_000, other = NOW - 50_000;
		write(s, at, 0, false, at + 45_000, 100);
		write(s, at, 1, true, at + 90_000, 200);
		write(s, other, 0, true, other + 45_000, 50);
		var d = tmp.getRoot().toPath().resolve("pending/s" + at);
		Files.write(d.resolve("notes.txt"), new byte[]{9});
		Files.write(d.resolve("2.0._1_2.tape.part"), new byte[]{9});
		var out = new java.io.ByteArrayOutputStream();
		assertEquals(2, s.export(at, out));
		var got = new TreeMap<String, byte[]>();
		try (var z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(out.toByteArray()))) {
			for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
				assertEquals(java.util.zip.ZipEntry.STORED, e.getMethod());
				got.put(e.getName(), z.readAllBytes());
			}
		}
		var p = "s" + at + "/";
		assertEquals(new TreeSet<>(List.of(p + "who.txt", p + "0.0.toa_" + at + "_" + (at + 45_000) + ".tape", p + "1.1.toa_" + (at + 45_000) + "_" + (at + 90_000) + ".tape",
			p + "img-" + "a".repeat(64) + ".png", p + "rl-" + "b".repeat(64) + ".json")), got.keySet());
		assertArrayEquals(bytes(200), got.get(p + "1.1.toa_" + (at + 45_000) + "_" + (at + 90_000) + ".tape"));
		assertEquals("Zezima\n123\n", new String(got.get(p + "who.txt"), StandardCharsets.UTF_8));
		assertEquals(List.of(at, other), s.recordings().stream().map(r -> r[0]).collect(java.util.stream.Collectors.toList()));
		assertEquals(90_000L, s.recordings().get(0)[1]);
	}

	@Test public void anExportIsNamedForItsCharacterAndStartSafelyOnAnyOs() {
		var utc = java.time.ZoneOffset.UTC;
		assertEquals("Iron Zez 2027-01-15 08-00.anvilreel", LocalTapes.fileName("Iron\u00a0Zez", NOW, utc));
		assertEquals("Recording 1970-01-01 00-00.anvilreel", LocalTapes.fileName("../:*?", 0, utc));
	}
}
