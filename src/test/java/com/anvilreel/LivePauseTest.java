package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

/** A logout or a hop while live is a pause, not the end: the same stream resumes, another account ends it. */
public class LivePauseTest {
	/** The plugin with its posts recorded instead of sent, live allowed. */
	static class Rig extends ReelPlugin {
		final List<String> sent = new CopyOnWriteArrayList<>();
		final List<String> last = new CopyOnWriteArrayList<>();
		final List<String[]> lastAs = new CopyOnWriteArrayList<>();
		boolean allowed = true;
		Rig() {
			gson = new Gson();
			executor = Executors.newSingleThreadScheduledExecutor();
			api = new ReelApi(null, gson);
			api.rsn = "Iron Bob";
			api.accountHash = "111";
		}
		@Override boolean tapeOn() { return allowed; }
		@Override void postReplay(String token, long from, long to, boolean full) { sent.add(token); }
		@Override void sendLast(String token, byte[] gz, String[] as, Runnable done) { last.add(token); lastAs.add(as); }
		void settle() throws InterruptedException {
			executor.shutdown();
			assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
		}
		/** The batch interval passed (the clock moved back instead of waiting). */
		void later(long ms) throws InterruptedException {
			// Each batch up before the next (three still going up would hold the next back).
			while (liveBusy.get() > 0) Thread.sleep(1);
			liveTo -= ms;
			if (liveOut != 0) liveOut -= ms;
		}
	}

	static boolean ended(String token) { return token.split("\\.")[2].equals("1"); }
	static boolean key(String token) { return token.split("\\.")[3].equals("1"); }
	static String stream(String token) { return token.split("\\.")[0]; }

	@Test public void aLogoutPausesAndTheSameAccountResumesTheSameStream() throws Exception {
		var r = new Rig();
		r.live(true);
		long at = r.liveAt;
		r.livePause(SceneTape.PAUSE_OUT, Util.now());
		assertTrue("still live while logged out", r.living());
		for (int i = 0; i < 3; i++) {
			r.later(ReelPlugin.LIVE_PAUSE_EVERY_MS);
			r.liveBeat(Util.now());
		}
		r.liveBack("111");
		assertEquals("resumed", 0, r.liveOut);
		r.later(2_000);
		r.live(true);
		r.settle();
		assertEquals("a batch each pause beat due, then the return", 4, r.sent.size());
		for (var t : r.sent) {
			assertEquals("one stream throughout", "l" + at, stream(t));
			assertFalse("never ended: " + t, ended(t));
		}
		assertTrue("the batch after the return is whole, so viewers resync", key(r.sent.get(r.sent.size() - 1)));
		assertTrue(r.last.isEmpty());
	}

	@Test public void pauseBatchesGoSlowerThanPlayButKeepTheStreamHeardFrom() throws Exception {
		var r = new Rig();
		r.live(true);
		r.livePause(SceneTape.PAUSE_HOP, Util.now());
		r.later(2_000);
		r.liveBeat(Util.now());
		r.later(ReelPlugin.LIVE_PAUSE_EVERY_MS);
		r.liveBeat(Util.now());
		r.settle();
		assertEquals("none 2 s in, one once 5 s passed", 1, r.sent.size());
		assertTrue("the site's idle end (3 min) is far longer", ReelPlugin.LIVE_PAUSE_EVERY_MS < 60_000);
	}

	@Test public void aPauseLongerThanTheGraceEndsTheStream() throws Exception {
		var r = new Rig();
		r.live(true);
		r.livePause(SceneTape.PAUSE_OUT, Util.now());
		r.later(ReelPlugin.LIVE_PAUSE_MAX_MS - 10_000);
		r.liveBeat(Util.now());
		assertTrue("still within the grace", r.living());
		r.later(10_000);
		r.liveBeat(Util.now());
		assertFalse(r.living());
		assertEquals(0, r.liveOut);
		r.settle();
		assertTrue("its last batch says it ended", ended(r.sent.get(r.sent.size() - 1)));
		assertEquals("10 minutes", 600_000, ReelPlugin.LIVE_PAUSE_MAX_MS);
	}

	@Test public void stopOrTheRecordingSwitchEndsAPausedStream() throws Exception {
		var r = new Rig();
		r.live(true);
		r.livePause(SceneTape.PAUSE_OUT, Util.now());
		r.allowed = false;
		r.liveBeat(Util.now());
		assertFalse(r.living());
		r.settle();
		assertTrue(ended(r.sent.get(r.sent.size() - 1)));
	}

	@Test public void anotherAccountEndsTheStreamAsItsOwnAccountAndTheTapeStartsAfresh() throws Exception {
		var r = new Rig();
		r.live(true);
		long at = r.liveAt;
		r.livePause(SceneTape.PAUSE_OUT, Util.now());
		// The next account's name already on the API (the tick renamed it): the last batch still goes as the stream's.
		r.api.rsn = "Someone Else";
		r.api.accountHash = "222";
		r.liveBack("222");
		assertFalse("never continued as someone else", r.living());
		assertEquals(1, r.last.size());
		assertEquals("l" + at, stream(r.last.get(0)));
		assertTrue(ended(r.last.get(0)));
		assertArrayEquals(new String[]{"Iron Bob", "111"}, r.lastAs.get(0));
		assertTrue("nothing of the old account carried on", r.tape.frames.isEmpty() && r.tape.base.isEmpty());
		// Their own stream starts afresh, under a new start.
		r.live(true);
		assertNotEquals(0, r.liveAt);
		assertArrayEquals(new String[]{"Someone Else", "222"}, r.liveAs);
		r.settle();
	}

	@Test public void aPauseTickCarriesOnlyTheMarkerAndNeverLeaksIntoAKeyFrameAfter() throws Exception {
		var t = new SceneTape();
		long now = Util.now() - 10_000;
		t.frames.add(new Object[]{now, 1, SceneTape.L(), SceneTape.L(), SceneTape.L(), new HashMap<>(Map.of("inv", new int[]{995, 10})), 77});
		t.pause(now + 600, SceneTape.PAUSE_OUT);
		t.pause(now + 1_600, SceneTape.PAUSE_HOP);
		t.frames.add(new Object[]{now + 2_200, 1, SceneTape.L(), SceneTape.L(), SceneTape.L(), new HashMap<>(Map.of("brb", 0)), 90});
		var all = TapeReader.read(t.cut(now, now + 3_000, new Gson(), true)).getAsJsonArray("frames");
		var p = all.get(1).getAsJsonArray();
		assertEquals("on the last tick's plane", 1, p.get(1).getAsInt());
		var u = p.get(5).getAsJsonObject();
		assertEquals(1, u.get("brb").getAsInt());
		assertEquals(SceneTape.PAUSE_OUT, u.get("pz").getAsInt());
		assertEquals("only the marker", 2, u.size());
		assertEquals(SceneTape.PAUSE_HOP, all.get(2).getAsJsonArray().get(5).getAsJsonObject().get("pz").getAsInt());
		// A key frame cut after the return: the whole HUD, without the pause's flag.
		var k = TapeReader.read(t.cut(now + 2_000, now + 3_000, new Gson(), true)).getAsJsonArray("frames").get(0).getAsJsonArray().get(5).getAsJsonObject();
		assertFalse("pz is a tick's own", k.has("pz"));
		assertEquals(0, k.get("brb").getAsInt());
		assertTrue(k.has("inv"));
	}

	/** The site saving a kept stream as the recording: recording chunks skip while that's fresh and live; the end chunk always goes. */
	@Test
	public void keptStreamSkipsRecordingChunks() {
		long now = 1_000_000;
		assertTrue("fresh keep while live", ReelPlugin.keptLive(true, now - 2_000, now, false));
		assertFalse("stale keep", ReelPlugin.keptLive(true, now - 10_000, now, false));
		assertFalse("live off", ReelPlugin.keptLive(false, now - 2_000, now, false));
		assertFalse("keep false or absent", ReelPlugin.keptLive(true, 0, now, false));
		assertFalse("end chunk", ReelPlugin.keptLive(true, now - 2_000, now, true));
	}
}
