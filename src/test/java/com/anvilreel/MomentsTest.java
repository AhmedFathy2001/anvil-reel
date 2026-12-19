package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.JsonObject;
import java.util.*;
import org.junit.Test;

/** Moment detection from the game's own lines: one raw event per occurrence, kills paired with their time. */
public class MomentsTest {
	final Moments m = new Moments();

	List<JsonObject> say(long at, String... lines) {
		for (var l : lines) m.chat(l, null, at);
		return m.flush(at + Moments.PAIR_MS);
	}

	static JsonObject only(List<JsonObject> l, String kind) {
		var o = l.stream().filter(e -> kind.equals(e.get("kind").getAsString())).findFirst();
		assertTrue("no " + kind + " in " + l, o.isPresent());
		return o.get();
	}

	@Test public void aKillPairsWithItsTimeInEitherOrderAndAPbFollows() {
		var a = say(1_000, "Your Vorkath kill count is: 1,204.", "Fight duration: 1:12.60 (new personal best)");
		var k = only(a, "kill");
		assertEquals("Vorkath", k.get("npc").getAsString());
		assertEquals(1204, k.get("kc").getAsInt());
		assertEquals(72_600, k.get("timeMs").getAsLong());
		var pb = only(a, "pb");
		assertEquals(72_600, pb.get("timeMs").getAsLong());
		// Time first, and not a best: the explicit "Personal best:" is the old one, so no pb.
		var b = say(10_000, "Fight duration: 1:20.40. Personal best: 1:12.60", "Your Vorkath kill count is: 1,205.");
		assertEquals(80_400, only(b, "kill").get("timeMs").getAsLong());
		assertTrue(b.stream().noneMatch(e -> "pb".equals(e.get("kind").getAsString())));
		// Nothing goes before the pairing window is over.
		m.chat("Your Zulrah kill count is: 5.", null, 20_000);
		assertTrue(m.flush(20_100).isEmpty());
		assertEquals("Zulrah", only(m.flush(21_600), "kill").get("npc").getAsString());
	}

	@Test public void raidsCompleteWithTheirTotalAndRoomsSplit() {
		var r = say(1_000, "Wave 'The Maiden of Sugadinti' (Normal Mode) complete!Duration: 2:03.00");
		var room = only(r, "raid");
		assertEquals("room", room.get("stage").getAsString());
		assertEquals("The Maiden of Sugadinti", room.get("room").getAsString());
		assertEquals(123_000, room.get("timeMs").getAsLong());
		var t = say(5_000, "Challenge complete: The Wardens. Duration: 7:05.20. Total: 31:44.40");
		assertEquals("The Wardens", only(t, "raid").get("room").getAsString());
		// The ToA sub-times never stand for the raid's own time.
		var done = say(9_000, "Challenge time: 10:23. Total completion time: 34:50.00 (new personal best)", "Tombs of Amascut total completion time: 34:50.00 (new personal best)",
			"Your completed Tombs of Amascut count is: 42.");
		var c = only(done, "raid");
		assertEquals("complete", c.get("stage").getAsString());
		assertEquals("toa", c.get("raid").getAsString());
		assertEquals(2_090_000, c.get("timeMs").getAsLong());
		assertEquals("toa", only(done, "pb").get("raid").getAsString());
		var cox = say(20_000, "Congratulations - your raid is complete! Team size: Solo Duration: 1:02:30.0 (new personal best)", "Your completed Chambers of Xeric Challenge Mode count is: 3.");
		assertEquals("cox", only(cox, "raid").get("raid").getAsString());
		assertEquals(3_750_000, only(cox, "raid").get("timeMs").getAsLong());
	}

	@Test public void petsAndDropsNameTheKillJustBefore() {
		say(1_000, "Your Vorkath kill count is: 50.");
		var p = say(3_000, "You have a funny feeling like you're being followed.");
		assertEquals("Vorkath", only(p, "pet").get("npc").getAsString());
		assertEquals(50, only(p, "pet").get("kc").getAsInt());
		var d = say(4_000, "Valuable drop: 2 x Dragonbone necklace (1,203,000 coins)");
		var e = only(d, "drop");
		assertEquals("Dragonbone necklace", e.get("itemName").getAsString());
		assertEquals(2, e.get("quantity").getAsInt());
		assertEquals(1_203_000, e.get("valueGp").getAsLong());
		assertEquals("Vorkath", e.get("npc").getAsString());
		// Long after the kill: no source guessed.
		assertFalse(only(say(60_000, "You feel something weird sneaking into your backpack."), "pet").has("npc"));
	}

	@Test public void logSlotsTasksAndLevels() {
		assertEquals("Vorki", only(say(1, "New item added to your collection log: Vorki"), "clog").get("itemName").getAsString());
		var ca = only(say(2, "Congratulations, you've completed an Elite combat task: Whack-a-Mole (4 points)."), "ca");
		assertEquals("Whack-a-Mole", ca.get("task").getAsString());
		assertEquals("Elite", ca.get("tier").getAsString());
		var lv = only(say(3, "Congratulations, you've just advanced your Cooking level. You are now level 99."), "level");
		assertEquals("Cooking", lv.get("skill").getAsString());
		assertEquals(99, lv.get("level").getAsInt());
		assertTrue(say(4, "Welcome to Old School RuneScape.", "You eat the shark.").isEmpty());
	}

	@Test public void aDeathNamesWhatHadUsTargetedAtTheLastHitAndAWipeIsOnce() {
		m.targeted("Verzik Vitur", 1_000);
		m.hit(2_000);
		m.death("tob", 2_600);
		var d = only(m.flush(2_600), "death");
		assertEquals("Verzik Vitur", d.get("cause").getAsString());
		assertEquals("tob", d.get("raid").getAsString());
		// Nothing had us targeted lately (a mechanic, a fall): no cause.
		m.hit(50_000);
		m.death(null, 50_100);
		assertFalse(only(m.flush(50_100), "death").has("cause"));
		m.chat("Your party has failed.", "tob", 51_000);
		m.chat("Your party has failed.", "tob", 52_000);
		assertEquals(1, m.flush(53_000).stream().filter(e -> "wipe".equals(e.get("kind").getAsString())).count());
	}

	@Test public void aRaidChestIsPurpleWhenItHoldsAUnique() {
		m.chest("tob", new int[]{995, net.runelite.api.gameval.ItemID.SCYTHE_OF_VITUR_UNCHARGED}, i -> "Scythe of vitur (uncharged)", 1_000);
		var c = only(m.flush(1_000), "chest");
		assertTrue(c.get("purple").getAsBoolean());
		assertEquals("Scythe of vitur (uncharged)", c.get("itemName").getAsString());
		// The same opening again: once.
		m.chest("tob", new int[]{995}, i -> "", 2_000);
		assertTrue(m.flush(2_000).isEmpty());
		m.chest("cox", new int[]{995, 560}, i -> "", 90_000);
		assertFalse(only(m.flush(90_000), "chest").get("purple").getAsBoolean());
	}

	@Test public void everyEventHasItsOwnKeyAndTime() {
		var l = say(1_000, "New item added to your collection log: Vorki", "New item added to your collection log: Jar of decay");
		assertEquals(2, l.size());
		assertNotEquals(l.get(0).get("key"), l.get(1).get("key"));
		assertEquals("1970-01-01T00:00:01Z", l.get(0).get("at").getAsString());
	}

	@Test public void captionsReadLikeTheSite() {
		var k = Util.obj("kind", "kill", "npc", "Vorkath", "kc", 12);
		assertEquals("Bob killed Vorkath (kill 12)", Moments.caption("Bob", k));
		assertEquals("Bob set a personal best at Vorkath: 1:12.6", Moments.caption("Bob", Util.obj("kind", "pb", "npc", "Vorkath", "timeMs", 72_600)));
		assertEquals("Bob completed the Tombs of Amascut in 34:50.0", Moments.caption("Bob", Util.obj("kind", "raid", "stage", "complete", "raid", "toa", "timeMs", 2_090_000)));
		assertEquals("Bob got Dragonbone necklace (1,203,000 coins) from Vorkath", Moments.caption("Bob", Util.obj("kind", "drop", "itemName", "Dragonbone necklace", "valueGp", 1_203_000, "npc", "Vorkath")));
		assertEquals("1:02:30.0", Moments.fmt(3_750_000));
	}

	/** Each detector, one game line each: what it makes, and a near miss it doesn't. */
	@Test public void everyDetectorFiresOnItsLineAndNotOnANearMiss() {
		String[][] lines = {
			{"kill", "Your Zulrah kill count is: 12.", "Your Zulrah kill count is now hidden."},
			{"pet", "You have a funny feeling like you're being followed.", "You have a funny feeling."},
			{"clog", "New item added to your collection log: Tanzanite fang", "Collection log updated."},
			{"drop", "Valuable drop: Tanzanite fang (4,123,000 coins)", "Valuable drops are shown."},
			{"ca", "Congratulations, you've completed a hard combat task: Snake Rebound.", "You've completed a task."},
			{"level", "Congratulations, you've just advanced your Magic level. You are now level 80.", "Your Magic level is 80."},
			{"raid", "Challenge complete: Path of Het. Duration: 2:14.40", "Challenge started: Path of Het."},
		};
		long at = 1_000_000;
		for (var l : lines) {
			at += 100_000;
			only(say(at, l[1]), l[0]);
			at += 100_000;
			var miss = say(at, l[2]);
			assertTrue(l[0] + ": " + miss, miss.stream().noneMatch(e -> l[0].equals(e.get("kind").getAsString())));
		}
		// The wipe needs a raid.
		m.chat("Your party has failed.", null, at + 1);
		assertTrue(m.flush(at + 10_000).isEmpty());
	}

	@Test public void aLootKeyIsReadOffTheBroadcastThatNamesUs() {
		m.lootKey("Flat\u00a0Pint has opened a loot key worth 245,003 coins!", "Flat Pint", 1_000);
		assertEquals(245_003, only(m.flush(1_000), "lootkey").get("valueGp").getAsLong());
		// Clan and GIM both broadcast it: once.
		m.lootKey("Flat Pint has opened a loot key worth 245,003 coins!", "Flat Pint", 2_000);
		assertTrue(m.flush(2_000).isEmpty());
		// Someone else's key, and a near miss.
		m.lootKey("Gym Main has opened a loot key worth 9,000,000 coins!", "Flat Pint", 30_000);
		m.lootKey("Flat Pint has opened a chest worth 245,003 coins!", "Flat Pint", 30_000);
		assertTrue(m.flush(30_000).isEmpty());
		// The number can come blank: a key, no value (so never over the drop floor).
		m.lootKey("Flat Pint has opened a loot key worth  coins!", "flat pint", 50_000);
		assertFalse(only(m.flush(50_000), "lootkey").has("valueGp"));
	}

	@Test public void aPkNeedsOurHitThenTheirDeathSoonAfter() {
		m.hitPlayer("Zezima", 1_000);
		m.playerDied("Zezima", true, 4_000);
		assertEquals("Zezima", only(m.flush(4_000), "pk").get("victim").getAsString());
		// Once per death: the hit is used up.
		m.playerDied("Zezima", true, 4_600);
		// Died without our hit, or too long after it.
		m.playerDied("Lynx Titan", true, 5_000);
		m.hitPlayer("B0aty", 10_000);
		m.playerDied("B0aty", true, 10_000 + Moments.PK_MS + 1);
		// Our hit, but not in dangerous PvP.
		m.hitPlayer("Woox", 30_000);
		m.playerDied("Woox", false, 31_000);
		assertTrue(m.flush(40_000).isEmpty());
	}

	@Test public void onlyTheWildernessAndPvpWorldsAreDangerous() {
		var none = EnumSet.noneOf(net.runelite.api.WorldType.class);
		var pvp = EnumSet.of(net.runelite.api.WorldType.PVP);
		int wildy = 12_088;
		assertTrue(Moments.dangerousPvp(true, none, false, wildy));
		assertTrue(Moments.dangerousPvp(false, pvp, false, 12_850));
		assertFalse(Moments.dangerousPvp(false, none, false, 12_850));
		// DMM, PvP Arena and LMS worlds never.
		for (var w : List.of(net.runelite.api.WorldType.DEADMAN, net.runelite.api.WorldType.PVP_ARENA, net.runelite.api.WorldType.LAST_MAN_STANDING))
			assertFalse(w.name(), Moments.dangerousPvp(true, EnumSet.of(net.runelite.api.WorldType.PVP, w), false, wildy));
		// LMS in game and Soul Wars or PvP Arena fights (instances), even on a PvP world.
		assertFalse(Moments.dangerousPvp(false, pvp, true, 13_658));
		// Castle Wars' arena on a PvP world, above and below ground.
		assertFalse(Moments.dangerousPvp(false, pvp, false, 9_520));
		assertFalse(Moments.dangerousPvp(false, pvp, false, 9_620));
	}

	@Test public void pkAndLootKeyCaptions() {
		assertEquals("Bob killed Zezima", Moments.caption("Bob", Util.obj("kind", "pk", "victim", "Zezima")));
		assertEquals("Bob opened a loot key worth 245,003 coins", Moments.caption("Bob", Util.obj("kind", "lootkey", "valueGp", 245_003)));
		assertEquals("Bob opened a loot key", Moments.caption("Bob", Util.obj("kind", "lootkey")));
	}
}
