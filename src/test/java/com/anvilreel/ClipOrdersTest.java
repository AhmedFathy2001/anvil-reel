package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.JsonObject;
import java.util.*;
import org.junit.Test;

/** Signed in: Reel saves its own moments at once, never twice; the site's orders bring tokens, expire, and drop what it doesn't want. */
public class ClipOrdersTest {
	final ClipOrders o = new ClipOrders();
	static final long EXPIRY = 5_000;

	static LocalClips.Clip clip() { return new LocalClips.Clip(); }

	@Test public void ourMomentIsSavedOnceAndTheSiteOrderOnlyBringsItsToken() {
		assertTrue(o.mine("pet|1|0"));
		assertFalse("a repeat of the same moment", o.mine("pet|1|0"));
		var c = clip();
		assertEquals(ClipOrders.Act.WAIT, o.saved("pet|1|0", c));
		assertEquals("no second OBS save", ClipOrders.Act.UPLOAD, o.order("pet|1|0", "tok", false, 1, 2, EXPIRY));
		assertEquals("tok", o.token("pet|1|0"));
	}

	@Test public void theOrderBeforeTheFileUploadsOnSave() {
		o.mine("k");
		assertEquals(ClipOrders.Act.NONE, o.order("k", "tok", false, 1, 2, EXPIRY));
		assertEquals(ClipOrders.Act.UPLOAD, o.saved("k", clip()));
	}

	@Test public void anOrderForAMomentReelDidntSeeIsSavedUnlessItExpired() {
		assertEquals(ClipOrders.Act.SAVE, o.order("tile", "t1", false, 10_000, 14_000, EXPIRY));
		assertEquals("the same order again (a catch-up)", ClipOrders.Act.NONE, o.order("tile", "t2", false, 10_000, 14_500, EXPIRY));
		assertEquals("its newest token", "t2", o.token("tile"));
		assertEquals(ClipOrders.Act.NONE, o.order("old", "t", false, 10_000, 15_001, EXPIRY));
		assertEquals("a replay-only order saves no video", ClipOrders.Act.NONE, o.order("r", null, false, 10_000, 10_001, EXPIRY));
		assertEquals("no destination: saved, kept here", ClipOrders.Act.SAVE, o.order("nowhere", null, true, 10_000, 10_001, EXPIRY));
	}

	@Test public void whatTheSiteOrderedNothingForIsDroppedSavedOrNot() {
		o.mine("a");
		o.mine("b");
		o.mine("c");
		var a = clip();
		o.saved("a", a);
		o.order("b", "tok", false, 1, 2, EXPIRY);
		var drop = o.answered(List.of("a", "b", "c"), Set.of("b"));
		assertEquals(List.of(a), drop);
		assertEquals("saved after the answer: dropped too", ClipOrders.Act.DROP, o.saved("c", clip()));
		assertEquals(ClipOrders.Act.UPLOAD, o.saved("b", clip()));
	}

	@Test public void itRemembersOnlyTheLatestMoments() {
		for (int i = 0; i < 100; i++) o.mine("m" + i);
		assertEquals(64, o.byKey.size());
		assertTrue("an old key is free again", o.mine("m0"));
	}

	static JsonObject ev(String kind, Object... kv) {
		var e = Util.obj(kv);
		e.addProperty("kind", kind);
		return e;
	}

	@Test public void savedAtOnceOnlyForTheKindsThePersonClips() {
		var all = Set.of("pet", "drop", "chest", "death", "ca", "level", "clog", "kill", "pb", "raid", "pk", "lootkey");
		for (var k : List.of("kill", "pb", "pet", "clog", "death", "ca", "pk")) {
			assertTrue(k, ClipOrders.saveNow(ev(k), all, 1));
			assertFalse(k + " off", ClipOrders.saveNow(ev(k), Set.of(), 1));
		}
		assertTrue(ClipOrders.saveNow(ev("raid", "stage", "complete"), all, 1));
		assertFalse("a room: the site orders it", ClipOrders.saveNow(ev("raid", "stage", "room"), all, 1));
		assertTrue(ClipOrders.saveNow(ev("wipe"), all, 1));
		assertTrue(ClipOrders.saveNow(ev("chest", "purple", true), all, 1));
		assertFalse(ClipOrders.saveNow(ev("chest", "purple", false), all, 1));
		assertTrue(ClipOrders.saveNow(ev("drop", "valueGp", 2_000_000), all, 1_000_000));
		assertFalse(ClipOrders.saveNow(ev("drop", "valueGp", 20_000), all, 1_000_000));
		assertTrue(ClipOrders.saveNow(ev("lootkey", "valueGp", 2_000_000), all, 1_000_000));
		assertFalse(ClipOrders.saveNow(ev("lootkey", "valueGp", 20_000), all, 1_000_000));
		assertFalse("no value", ClipOrders.saveNow(ev("lootkey"), all, 1));
		assertFalse(ClipOrders.saveNow(ev("lootkey", "valueGp", 2_000_000), Set.of("drop"), 1));
		assertFalse("levels: the site decides", ClipOrders.saveNow(ev("level"), all, 1));
	}

	@Test public void a410WithANewerTokenTriesOnceMoreAndNeverOtherwise() throws Exception {
		o.order("k", "old", false, 1, 2, EXPIRY);
		var tried = new ArrayList<String>();
		o.order("k", "new", false, 1, 3, EXPIRY); // the catch-up's token, issued while "old" was on its way
		int code = ClipOrders.send("old", () -> o.token("k"), t -> { tried.add(t); return "new".equals(t) ? 200 : 410; });
		assertEquals(200, code);
		assertEquals(List.of("old", "new"), tried);
		tried.clear();
		assertEquals("no newer token: the 410 stands", 410, ClipOrders.send("new", () -> o.token("k"), t -> { tried.add(t); return 410; }));
		assertEquals(List.of("new"), tried);
		tried.clear();
		assertEquals(204, ClipOrders.send("new", () -> "newer", t -> { tried.add(t); return 204; }));
		assertEquals("only a 410 retries", List.of("new"), tried);
	}

	@Test public void aMomentTheSiteNeverAnsweredGoesToTheBacklogSavedBeforeOrAfter() throws Exception {
		var ev = ev("pet");
		o.mine("a", ev);
		o.mine("b");
		o.mine("gone");
		o.answered(List.of("gone"), Set.of());
		var a = clip();
		o.saved("a", a);
		assertEquals("the moment travels with its clip", ev, o.event("a"));
		assertEquals(List.of(a), o.unanswered(List.of("a", "b", "gone")));
		assertEquals("saved after giving up: straight to the backlog", ClipOrders.Act.BACKLOG, o.saved("b", clip()));
		assertEquals("not wanted stays dropped", ClipOrders.Act.DROP, o.saved("gone", clip()));
		// A held clip isn't offered for backlog upload until it's let go.
		var dir = java.nio.file.Files.createTempDirectory("reel-held");
		var f = java.nio.file.Files.createFile(dir.resolve("Replay 2026-12-12 10-00-00.mp4"));
		var k = new LocalClips(net.runelite.client.util.Filepath.Unchecked.getRooted(dir.resolve("kept")), new com.google.gson.Gson(), 1L << 30, 100);
		k.obs = net.runelite.client.util.Filepath.Unchecked.getRooted(dir);
		var c = k.add(net.runelite.client.util.Filepath.Unchecked.getRooted(dir).join(f.getFileName().toString()), false, ev, "x", false, 1);
		c.held = true;
		assertTrue(k.waiting().isEmpty());
		c.held = false;
		assertEquals(List.of(c), k.waiting());
	}
}
