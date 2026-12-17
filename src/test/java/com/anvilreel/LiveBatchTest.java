package com.anvilreel;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

/** Live batches never leave a hole in their numbers: a blip is sent again, a busy link carries the ticks on. */
public class LiveBatchTest {
	/** retried, run at once (the plugin schedules each try on its executor), the pauses it asked for noted. */
	static Object[] retriedNow(ReelPlugin.Post p, int tries, List<Long> pauses) {
		Object[][] out = {null};
		boolean[] done = {false};
		ReelPlugin.retried(p, tries, 100, (r, ms) -> { pauses.add(ms); r.run(); }, a -> { out[0] = a; done[0] = true; });
		assertTrue("always answers", done[0]);
		return out[0];
	}

	@Test public void aGatewayErrorOrNoAnswerIsSentAgainAfterAGrowingPauseNeverASleep() {
		var answers = new ArrayDeque<Object>(List.of(502, new IOException("reset"), 200));
		int[] calls = {0};
		var pauses = new ArrayList<Long>();
		var a = retriedNow(() -> {
			calls[0]++;
			var x = answers.poll();
			if (x instanceof IOException) throw (IOException) x;
			return new Object[]{x, null};
		}, 3, pauses);
		assertEquals(200, a[0]);
		assertEquals(3, calls[0]);
		assertEquals(List.of(100L, 200L), pauses);
	}

	@Test public void aRefusalIsNotSentAgainAndTriesRunOut() {
		int[] calls = {0};
		var pauses = new ArrayList<Long>();
		assertEquals(400, retriedNow(() -> { calls[0]++; return new Object[]{400, null}; }, 3, pauses)[0]);
		assertEquals("a 400 is the site's answer, not a blip", 1, calls[0]);
		assertTrue(pauses.isEmpty());
		calls[0] = 0;
		assertEquals(503, retriedNow(() -> { calls[0]++; return new Object[]{503, null}; }, 3, pauses)[0]);
		assertEquals(3, calls[0]);
		assertNull("no answer at all: null", retriedNow(() -> { throw new IOException("down"); }, 2, new ArrayList<>()));
	}

	/** The plugin with its posts recorded instead of sent. */
	static class Rig extends ReelPlugin {
		final List<String> sent = new CopyOnWriteArrayList<>();
		final List<long[]> spans = new CopyOnWriteArrayList<>();
		@Override void postReplay(String token, long from, long to, boolean full) { sent.add(token); spans.add(new long[]{from, to}); }
	}

	@Test public void lowLatencySendsEveryTickElseEveryOther() throws Exception {
		assertEquals(1_100, ReelPlugin.liveEvery(false));
		assertTrue("a tick (600 ms) is enough at low latency", ReelPlugin.liveEvery(true) <= 550);
		for (boolean low : new boolean[]{false, true}) {
			var r = new Rig();
			r.executor = Executors.newSingleThreadScheduledExecutor();
			try {
				if (low) { var m = new com.google.gson.JsonObject(); m.addProperty("liveLowLatency", true); r.me = m; }
				r.live(true);
				// Ten game ticks, 600 ms apart (the clock moved back instead of waiting), each batch up before the next tick.
				for (int i = 0; i < 10; i++) { r.liveTo -= 600; r.live(true); while (r.liveBusy.get() > 0) Thread.sleep(1); }
				r.executor.shutdown();
				assertTrue(r.executor.awaitTermination(5, TimeUnit.SECONDS));
				// Low latency: the first batch at once (going live), then one a tick.
				assertEquals(low ? "every tick" : "every other tick", low ? 11 : 5, r.sent.size());
			} finally {
				r.executor.shutdownNow();
			}
		}
	}

	@Test public void busyUploadsCarryTheTicksOnInsteadOfSkippingANumber() throws Exception {
		var r = new Rig();
		r.executor = Executors.newSingleThreadScheduledExecutor();
		try {
			r.live(true);
			r.liveTo -= 2_000;
			r.live(true);
			// Three still going up: this batch waits (no number used, its ticks kept).
			r.liveBusy.set(3);
			long carriedFrom = r.liveTo + 1;
			r.liveTo -= 2_000;
			carriedFrom -= 2_000;
			r.live(true);
			assertEquals("nothing used while busy", 1, r.liveSeq);
			r.liveBusy.set(0);
			r.live(true);
			r.executor.shutdown();
			assertTrue(r.executor.awaitTermination(5, TimeUnit.SECONDS));
			assertEquals(2, r.sent.size());
			assertTrue(r.sent.get(0).contains(".0."));
			assertTrue("the next number follows on: " + r.sent.get(1), r.sent.get(1).contains(".1."));
			assertEquals("the waiting ticks go with it", carriedFrom, r.spans.get(1)[0]);
		} finally {
			r.executor.shutdownNow();
		}
	}
}
