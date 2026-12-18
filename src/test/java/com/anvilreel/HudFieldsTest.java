package com.anvilreel;

import static org.junit.Assert.*;
import java.util.*;
import net.runelite.api.*;
import org.junit.Test;

/** HUD fidelity data: slot numbers from item names, prices once per id (a cut's first frame has them all), ground items' timers. */
public class HudFieldsTest {
	static Client client(Map<Integer, String> names) {
		Map<String, Object> m = new HashMap<>();
		m.put("getItemDefinition", (TapeRig.Fn) a -> TapeRig.fake(ItemComposition.class, Map.of("getName", names.getOrDefault((Integer) a[0], "Coins"))));
		return TapeRig.fake(Client.class, m);
	}

	@Test public void slotNumbersComeFromTheItemNameNotTheDrawnText() {
		var t = new SceneTape();
		var c = client(Map.of(2434, "Prayer potion(4)", 139, "Prayer potion(3)", 2552, "Ring of dueling(8)", 995, "Coins", 4151, "Abyssal whip"));
		// [id, qty] per slot: prayer pots in 0 and 2, coins in 1, an empty slot, the ring in 4.
		var inv = new int[]{2434, 1, 995, 5000, 139, 1, -1, 0, 2552, 1, 4151, 1};
		assertArrayEquals(new int[]{0, 4, 2, 3, 4, 8}, t.nums(c, inv));
	}

	@Test public void pricesAddUpSoACutsFirstFrameHasThemAll() {
		Map<String, Object> st = new HashMap<>();
		SceneTape.into(st, new Object[]{0L, 0, null, null, null, new HashMap<>(Map.of("gip", List.of(4151, 1_500_000))), 0});
		SceneTape.into(st, new Object[]{1L, 0, null, null, null, new HashMap<>(Map.of("inv", new int[0])), 0});
		SceneTape.into(st, new Object[]{2L, 0, null, null, null, new HashMap<>(Map.of("gip", List.of(995, 1))), 0});
		assertEquals(List.of(4151, 1_500_000, 995, 1), st.get("gip"));
	}

	static TileObject obj(int id, int x, int y) {
		return TapeRig.fake(TileObject.class, Map.of("getId", id, "getWorldLocation", new net.runelite.api.coords.WorldPoint(x, y, 0)));
	}

	@Test public void mapLoadedObjectsThatGoAreListedUntilTheNextLoad() {
		var t = new SceneTape();
		var pillar = obj(32862, 3290, 4249);
		var door = obj(1, 3200, 3200);
		// Loading: the map's objects come, and the old scene's going isn't the scene changing.
		t.loaded();
		t.loc(pillar, 10);
		t.gone(obj(5, 1, 1), 10);
		assertTrue(t.dr.isEmpty());
		t.live = true;
		// In play: a door opens (comes, then goes again), a pillar the map loaded falls.
		t.loc(door, 0);
		t.gone(door, 0);
		assertTrue("one that came in play just leaves dl", t.dr.isEmpty() && t.locs.isEmpty());
		t.gone(pillar, 10);
		assertEquals(1, t.dr.size());
		assertArrayEquals(new int[]{32862, 3290, 4249, 0, 10}, t.dr.get(0));
		t.loaded();
		assertTrue("cleared on the next load", t.dr.isEmpty());
		assertFalse(t.live);
	}

	@Test public void aMapObjectThatComesBackAsItWasLeavesDrAndStaysOutOfDl() {
		var t = new SceneTape();
		var shut = obj(1535, 3200, 3200);
		var open = obj(1536, 3201, 3200);
		t.live = true;
		// The map's shut door goes, an open one comes; then it shuts again: the map's own door, as loaded.
		t.gone(shut, 0);
		t.loc(open, 1);
		assertEquals(1, t.dr.size());
		assertEquals(1, t.locs.size());
		t.gone(open, 1);
		t.loc(obj(1535, 3200, 3200), 0);
		assertTrue("back as the map had it: neither gone nor added " + t.dr.size() + " " + t.locs.size(), t.dr.isEmpty() && t.locs.isEmpty());
		// Back on another config (turned): still a change, so it is listed.
		t.gone(shut, 0);
		t.loc(obj(1535, 3200, 3200), 2);
		assertEquals(1, t.dr.size());
		assertEquals(1, t.locs.size());
	}

	/** Keys the site reads through a template in a loop (lib/replay3d/overlays/hub.ts betterNpcHighlight, groundItems.ts highlight_<id>), which its key list misses. */
	@Test public void betterNpcHighlightsStylesAndGroundItemColoursGo() {
		var bnh = SceneTape.KEYS.get("BetterNpcHighlight");
		for (var s : List.of("tile", "trueTile", "swTile", "swTrueTile", "hull", "outline"))
			for (var k : List.of("Highlight", "Ids", "Names", "UseGlobalColor", "Lines", "Color", "FillColor", "Width")) assertTrue(s + k, bnh.matcher(s + k).matches());
		for (int i = 1; i <= 5; i++) {
			assertTrue(bnh.matcher("presetColor" + i).matches());
			assertTrue(bnh.matcher("presetFillColor" + i).matches());
		}
		assertFalse(bnh.matcher("presetColor6").matches());
		assertTrue(SceneTape.KEYS.get("grounditems").matcher("highlight_4151").matches());
		assertFalse(SceneTape.KEYS.get("grounditems").matcher("highlight_x").matches());
	}

	@Test public void settingsAreHashedOnlyWhenTheyChangeNotEveryTick() {
		var t = new SceneTape();
		var a = new TreeMap<>(Map.of("gpu", "on", "sb", "1,2,3,4"));
		var r1 = t.rlRef(a);
		// The status bars' place makes a fresh map every tick: same settings, same reference, nothing hashed again.
		var r2 = t.rlRef(new TreeMap<>(a));
		assertSame(r1, r2);
		assertEquals(1, t.rlJson.size());
		var b = new TreeMap<>(a);
		b.put("sb", "1,2,3,5");
		var r3 = t.rlRef(b);
		assertNotEquals(r1.get("$rl"), r3.get("$rl"));
		assertEquals(2, t.rlJson.size());
	}

	@Test public void onlyTheListedGroupsGoAndANameMayHoldSpaces() {
		Map<String, String> cfg = new HashMap<>(Map.of(
			"Custom Vital Bars.hitpointsMainColour", "-65536", "tobqol.maidenCrabProcDisplay", "true", "secret.token", "x", "chatfilter.filterType", "CENSOR_WORDS",
			"runelite.chatfilterplugin", "true", "runelite.coxvanguardsplugin", "false", "vanguards.showHps", "true", "runelite.coxthievingplugin", "false", "thieving.grubRate", "1"));
		var rl = groups(cfg);
		assertEquals("-65536", rl.get("Custom Vital Bars.hitpointsMainColour"));
		assertEquals("on", rl.get("Custom Vital Bars"));
		assertEquals("true", rl.get("tobqol.maidenCrabProcDisplay"));
		assertEquals("CENSOR_WORDS", rl.get("chatfilter.filterType"));
		assertFalse("never a group not listed", rl.keySet().stream().anyMatch(k -> k.startsWith("secret")));
		assertFalse("vanguards follows runelite.coxvanguardsplugin", rl.containsKey("vanguards"));
		assertFalse("a hub plugin switched off", rl.containsKey("thieving"));
		assertFalse("a hub plugin with no settings isn't listed", rl.containsKey("crabsolver"));
		assertFalse("off by default: xp globes", rl.containsKey("xpglobes"));
		for (var k : List.of("prayermarkersplugin", "customvitalbarsplugin", "partyplugin2", "coxvanguardsplugin", "theatreqolplugin")) assertTrue(k, SceneTape.RUNELITE_KEYS.matcher(k).matches());
		assertFalse(SceneTape.RUNELITE_KEYS.matcher("vanguardsplugin").matches());
		assertTrue(SceneTape.DRAWN_HUB.containsAll(List.of("prayer-markers", "custom-vital-bars")));
		assertTrue(SceneTape.BASE_VARS.containsAll(List.of(2450, 2451, 12290, 12138, 12288, 12292, 12293, 12414, 5438, 12867, ~272)));
	}

	@Test public void lineMarkersGoAsTheLoadedRegionsLinesOnlyNeverAGroupsName() {
		// Region 12850 is x 3200..3263, y 3200..3263 (Lumbridge).
		var json = "[{\"id\":1,\"name\":\"My secret route\",\"visible\":true,\"collapsed\":false,\"lines\":["
			+ "{\"colour\":\"#80FF0000\",\"edge\":\"NORTH\",\"width\":3.0,\"location\":{\"x\":3222,\"y\":3218,\"plane\":0}},"
			+ "{\"colour\":{\"value\":-256},\"edge\":\"WEST\",\"width\":1.5,\"location\":{\"x\":3100,\"y\":3500,\"plane\":0}}]},"
			+ "{\"id\":2,\"name\":\"Hidden\",\"visible\":false,\"collapsed\":false,\"lines\":[{\"colour\":\"#FFFFFF\",\"edge\":\"EAST\",\"width\":2,\"location\":{\"x\":3210,\"y\":3210,\"plane\":0}}]}]";
		var rl = groups(new HashMap<>(Map.of("linemarkers.markers", json, "linemarkers.defaultColour", "-1", "runelite.linemarkerplugin", "true")));
		assertEquals("on", rl.get("linemarkers"));
		assertEquals("[[3222,3218,0,3,3.0,-2130771968]]", rl.get("linemarkers.markers"));
		assertFalse(rl.toString().contains("secret"));
		assertFalse("the default colour isn't drawn", rl.containsKey("linemarkers.defaultColour"));
		assertEquals("[]", SceneTape.lines("not json", Set.of("region_12850")));
		assertEquals("[[3210,3210,0,1,2.0,-1]]", SceneTape.lines(json.replace("\"visible\":false", "\"visible\":true").replace("My secret route", "x").replace("\"x\":3222", "\"x\":3000"), Set.of("region_12850")));
	}

	@Test public void theSmallRedrawsAreRecordedOnlyWhenOn() {
		var off = groups(new HashMap<>(Map.of("fpscontrol.drawFps", "true", "prayer.prayerFlickLocation", "PRAYER_ORB", "runelite.prayerplugin", "false")));
		assertFalse("FPS Control is off by default", off.containsKey("fpscontrol"));
		assertFalse("Prayer switched off", off.containsKey("prayer"));
		var on = groups(new HashMap<>(Map.of("fpscontrol.drawFps", "true", "fpscontrol.maxFps", "50", "runelite.fpsplugin", "true", "prayer.prayerFlickLocation", "PRAYER_ORB",
			"prayer.prayerFlickColor", "-16711681", "wildernesslines.show20Line", "true", "example.fillHeart", "false", "amuletOfBounty.onlyActiveNearAllotment", "false")));
		assertEquals("true", on.get("fpscontrol.drawFps"));
		assertFalse(on.containsKey("fpscontrol.maxFps"));
		assertEquals("PRAYER_ORB", on.get("prayer.prayerFlickLocation"));
		assertEquals("true", on.get("wildernesslines.show20Line"));
		assertEquals("false", on.get("example.fillHeart"));
		assertEquals("false", on.get("amuletOfBounty.onlyActiveNearAllotment"));
		for (var k : List.of("fpsplugin", "wildernesslinesplugin", "linemarkerplugin", "amuletofbountyalerterplugin", "protectitemnotifyplugin", "imbuedheartnotifierplugin"))
			assertTrue(k, SceneTape.RUNELITE_KEYS.matcher(k).matches());
		assertTrue(SceneTape.DRAWN_HUB.containsAll(List.of("wilderness-multi-lines", "line-markers", "amulet-of-bounty-alerter", "protect-item-notifier", "imbued-heart-notifier")));
		assertTrue("in the Wilderness", SceneTape.BASE_VARS.contains(5963));
	}

	@Test public void attackTimerMetronomeKeepsOnlyItsTickTextSettings() {
		var on = groups(new HashMap<>(Map.of("attacktimermetronome.countColor", "-16711681", "attacktimermetronome.onlyCountLostTicks", "true",
			"attacktimermetronome.debugLogs", "true", "attacktimermetronome.attackBarStyle", "AUTO")));
		assertEquals("on", on.get("attacktimermetronome"));
		assertEquals("-16711681", on.get("attacktimermetronome.countColor"));
		assertEquals("true", on.get("attacktimermetronome.onlyCountLostTicks"));
		assertFalse(on.containsKey("attacktimermetronome.debugLogs"));
		assertFalse(on.containsKey("attacktimermetronome.attackBarStyle"));
		assertFalse("switched off", groups(new HashMap<>(Map.of("attacktimermetronome.fontSize", "15", "runelite.attacktimermetronomeplugin", "false"))).containsKey("attacktimermetronome"));
		assertTrue(SceneTape.RUNELITE_KEYS.matcher("attacktimermetronomeplugin").matches());
		assertTrue(SceneTape.DRAWN_HUB.contains("attacktimer"));
		assertTrue("the attack style (rapid)", SceneTape.BASE_VARS.contains(~43));
	}

	@Test public void agilityIsOnByDefaultAndKeepsOnlyItsHighlightSettings() {
		var on = groups(new HashMap<>(Map.of("agility.highlightShortcuts", "false", "agility.overlayColor", "-16711936", "agility.showLapCount", "true")));
		assertEquals("on", on.get("agility"));
		assertEquals("false", on.get("agility.highlightShortcuts"));
		assertEquals("-16711936", on.get("agility.overlayColor"));
		assertFalse(on.containsKey("agility.showLapCount"));
		assertFalse("switched off", groups(new HashMap<>(Map.of("runelite.agilityplugin", "false"))).containsKey("agility"));
		assertTrue(SceneTape.RUNELITE_KEYS.matcher("agilityplugin").matches());
	}

	@Test public void timersCaKeepsOnlyItsPanelSettings() {
		assertFalse("nothing stored", groups(new HashMap<>()).containsKey("timersCaKat"));
		var on = groups(new HashMap<>(Map.of("timersCaKat.showYamaSplits", "false", "timersCaKat.displayTicksRemaining", "50", "timersCaKat.dukeShow", "true")));
		assertEquals("on", on.get("timersCaKat"));
		assertEquals("false", on.get("timersCaKat.showYamaSplits"));
		assertEquals("50", on.get("timersCaKat.displayTicksRemaining"));
		// Every boss's Show and the splits' settings the site draws by; nothing else of the group.
		assertEquals("true", on.get("timersCaKat.dukeShow"));
		var more = groups(new HashMap<>(Map.of("timersCaKat.maggotkingShow", "false", "timersCaKat.araxxorStop", "NEVER", "timersCaKat.prepTime", "ON_DEATH", "timersCaKat.hueycoatl", "false", "timersCaKat.timerType", "TIMER")));
		assertEquals("false", more.get("timersCaKat.maggotkingShow"));
		assertEquals("NEVER", more.get("timersCaKat.araxxorStop"));
		assertEquals("ON_DEATH", more.get("timersCaKat.prepTime"));
		assertEquals("false", more.get("timersCaKat.hueycoatl"));
		assertFalse(more.containsKey("timersCaKat.timerType"));
		assertFalse("switched off", groups(new HashMap<>(Map.of("timersCaKat.yamaShow", "true", "runelite.timerscaplugin", "false"))).containsKey("timersCaKat"));
		assertTrue(SceneTape.RUNELITE_KEYS.matcher("timerscaplugin").matches());
		assertTrue(SceneTape.DRAWN_HUB.contains("timers-ca"));
	}

	@Test public void collectionLogLuckKeepsItsSwitchesAndMathsSettingsOnly() {
		assertFalse("nothing stored", groups(new HashMap<>()).containsKey("collectionlogluck"));
		var on = groups(new HashMap<>(Map.of("collectionlogluck.avg_personal_cox_points", "45000", "collectionlogluck.show_luck_background_on_collection_log", "false",
			"collectionlogluck.num_maggot_king_eggs_taken_key", "2", "collectionlogluck.shellbane_gryphon_kc_pre_buff2", "6", "collectionlogluck.collection_log_luck_version", "v1.2.5")));
		assertEquals("on", on.get("collectionlogluck"));
		assertEquals("45000", on.get("collectionlogluck.avg_personal_cox_points"));
		assertEquals("false", on.get("collectionlogluck.show_luck_background_on_collection_log"));
		assertEquals("2", on.get("collectionlogluck.num_maggot_king_eggs_taken_key"));
		assertEquals("6", on.get("collectionlogluck.shellbane_gryphon_kc_pre_buff2"));
		assertFalse(on.containsKey("collectionlogluck.collection_log_luck_version"));
		assertFalse("switched off", groups(new HashMap<>(Map.of("collectionlogluck.avg_nex_contribution", "0.3", "runelite.collectionlogluckplugin", "false"))).containsKey("collectionlogluck"));
		assertTrue(SceneTape.RUNELITE_KEYS.matcher("collectionlogluckplugin").matches());
		assertTrue(SceneTape.DRAWN_HUB.contains("collection-log-luck"));
	}

	@Test public void entityHiderRecordsItsHideSwitchesOnlyWhileOn() {
		var on = groups(new HashMap<>(Map.of("runelite.entityhiderplugin", "true", "entityhider.hidePlayers", "false", "entityhider.hideNPCs2D", "true",
			"entityhider.hideLocalPlayer2D", "true", "entityhider.hideRandomEvents", "true", "entityhider.somethingElse", "x")));
		assertEquals("on", on.get("entityhider"));
		assertEquals("false", on.get("entityhider.hidePlayers"));
		assertEquals("true", on.get("entityhider.hideNPCs2D"));
		assertEquals("true", on.get("entityhider.hideLocalPlayer2D"));
		assertEquals("true", on.get("entityhider.hideRandomEvents"));
		assertFalse(on.containsKey("entityhider.somethingElse"));
		assertFalse("off by default", groups(new HashMap<>(Map.of("entityhider.hidePlayers", "true"))).containsKey("entityhider"));
		assertTrue("a switch reads the settings again", SceneTape.GROUP_NAMES.contains("entityhider"));
		assertTrue("defaults when not stored", SceneTape.ehOn(Map.of(), "hidePlayers", true));
		assertFalse(SceneTape.ehOn(Map.of("entityhider.hidePlayers", "false"), "hidePlayers", true));
	}

	@Test public void entityHiderFactsAreWhatItsRulesLookUp() {
		var me = TapeRig.fake(Player.class, Map.of("getName", "Me"));
		var friend = TapeRig.fake(Player.class, Map.of("getName", "Pal", "isFriend", true, "isClanMember", true));
		var ignored = TapeRig.fake(Player.class, Map.of("getName", "Foe"));
		var noName = TapeRig.fake(Player.class, Map.of());
		var petComp = TapeRig.fake(NPCComposition.class, Map.of("isFollower", true));
		var pet = TapeRig.fake(NPC.class, Map.of("getComposition", petComp));
		var mine = TapeRig.fake(NPC.class, Map.of("getComposition", petComp));
		var dead = TapeRig.fake(NPC.class, Map.of("getComposition", TapeRig.fake(NPCComposition.class, Map.of())));
		java.util.function.Predicate<NPC> dying = n -> n == dead;
		java.util.function.Predicate<String> party = "Pal"::equals, ign = "Foe"::equals;
		assertEquals(0, SceneTape.hiderFacts(me, me, mine, dying, party, ign));
		assertEquals(SceneTape.EH_FRIEND | SceneTape.EH_CLAN | SceneTape.EH_PARTY, SceneTape.hiderFacts(friend, me, mine, dying, party, ign));
		assertEquals(SceneTape.EH_IGNORED, SceneTape.hiderFacts(ignored, me, mine, dying, party, ign));
		assertEquals(SceneTape.EH_NONAME, SceneTape.hiderFacts(noName, me, mine, dying, party, ign));
		assertEquals(SceneTape.EH_PET, SceneTape.hiderFacts(pet, me, mine, dying, party, ign));
		assertEquals("your own pet is not someone else's", 0, SceneTape.hiderFacts(mine, me, mine, dying, party, ign));
		assertEquals(SceneTape.EH_DYING, SceneTape.hiderFacts(dead, me, mine, dying, party, ign));
	}

	static int[] eh(Map<String, String> rl, boolean npc, boolean local, int id, boolean atk, int f) {
		var on = new HashMap<>(rl);
		on.put("entityhider", "on");
		return new int[]{SceneTape.ehDraw(on, npc, local, id, atk, f, false) ? 1 : 0, SceneTape.ehDraw(on, npc, local, id, atk, f, true) ? 1 : 0};
	}

	@Test public void entityHiderVerdictsFollowItsRules() {
		var none = Map.<String, String>of();
		// Defaults: others hidden, model and 2D; you, friends and NPCs drawn.
		assertArrayEquals(new int[]{0, 0}, eh(none, false, false, -1, false, 0));
		assertArrayEquals(new int[]{1, 1}, eh(none, false, true, -1, false, 0));
		assertArrayEquals(new int[]{1, 1}, eh(none, false, false, -1, false, SceneTape.EH_FRIEND));
		assertArrayEquals(new int[]{1, 1}, eh(none, true, false, 3135, false, 0));
		assertArrayEquals("no name: always drawn", new int[]{1, 1}, eh(none, false, false, -1, false, SceneTape.EH_NONAME));
		var off = Map.of("entityhider.hidePlayers", "false", "entityhider.hidePlayers2D", "false");
		var friends = new HashMap<>(off);
		friends.put("entityhider.hideFriends", "true");
		assertArrayEquals(new int[]{0, 0}, eh(friends, false, false, -1, false, SceneTape.EH_FRIEND));
		assertArrayEquals("party first", new int[]{1, 1}, eh(friends, false, false, -1, false, SceneTape.EH_FRIEND | SceneTape.EH_PARTY));
		assertArrayEquals(new int[]{1, 0}, eh(Map.of("entityhider.hidePlayers", "false"), false, false, -1, false, 0));
		assertArrayEquals(new int[]{0, 1}, eh(Map.of("entityhider.hideLocalPlayer", "true"), false, true, -1, false, 0));
		// Attackers: players outright; NPCs follow the NPC switches when either is on.
		var atk = new HashMap<>(off);
		atk.put("entityhider.hideAttackers", "true");
		assertArrayEquals(new int[]{0, 0}, eh(atk, false, false, -1, true, SceneTape.EH_FRIEND));
		assertArrayEquals(new int[]{0, 0}, eh(atk, true, false, 3135, true, 0));
		assertArrayEquals(new int[]{1, 0}, eh(Map.of("entityhider.hideAttackers", "true", "entityhider.hideNPCs2D", "true"), true, false, 3135, true, 0));
		assertArrayEquals(new int[]{0, 0}, eh(Map.of("entityhider.hidePets", "true"), true, false, 3135, false, SceneTape.EH_PET));
		assertArrayEquals("a pet by its own switch", new int[]{1, 1}, eh(Map.of("entityhider.hideNPCs", "true"), true, false, 3135, false, SceneTape.EH_PET));
		assertArrayEquals(new int[]{0, 0}, eh(Map.of("entityhider.hideThralls", "true"), true, false, 15709, false, 0));
		assertArrayEquals(new int[]{1, 1}, eh(Map.of("entityhider.hideNPCs", "true"), true, false, 10878, false, 0));
		assertArrayEquals(new int[]{0, 0}, eh(Map.of("entityhider.hideRandomEvents", "true"), true, false, 5510, false, 0));
		assertArrayEquals("dying before attacking", new int[]{0, 0}, eh(Map.of("entityhider.hideDeadNpcs", "true"), true, false, 3135, true, SceneTape.EH_DYING));
		assertEquals(3, SceneTape.ehVerdict(Map.of(), false, false, -1, false, 0));
	}

	@Test public void chatKeepsLineBreaksAndSplitChatVars() {
		assertEquals("You eat the anglerfish.<br>It heals some health.", SceneTape.chatText("You eat the anglerfish.<br>It heals some health."));
		assertEquals("<col=ff0000>Red</col> <img=2>Iron us<br>two", SceneTape.chatText("<col=ff0000>Red</col> <img=2>Iron <u=000000>u</u><shad=0>s</shad><br>two"));
		assertEquals("plain", SceneTape.tags("<b>plain</b><br>"));
		assertTrue("split private chat and its colour", SceneTape.BASE_VARS.containsAll(List.of(~287, ~3008)));
		assertTrue("the health hud's NPC and its switch (Opponent Information)", SceneTape.BASE_VARS.containsAll(List.of(~1683, 12389)));
	}

	static Map<String, String> groups(Map<String, String> cfg) {
		return SceneTape.groups((g, k) -> cfg.get(g + "." + k), p -> cfg.keySet().stream().filter(k -> k.startsWith(p)).sorted().collect(java.util.stream.Collectors.toList()), Set.of("region_12850"));
	}

	@Test public void secretsAndListsNeverLeaveOnlyKeysTheSiteReads() {
		Map<String, String> cfg = new HashMap<>();
		for (var p : List.of("runelite.partyplugin2=true", "party.previousPartyId=6c3e-secret-party", "party.statusOverlayHealth=true",
			"runelite.chatfilterplugin=true", "chatfilter.filteredWords=alice,bob", "chatfilter.filteredNames=Zezima", "chatfilter.filteredRegex=sec.*", "chatfilter.filterType=REMOVE_MESSAGE",
			"chatfade.filteredWords=carol", "chatfade.allowedNames=Dave", "chatfade.ignoredRegex=x.*", "chatfade.fontType=BOLD",
			"thrallhelper.thrallEnabled=true", "thrallhelper.passphrase=hunter2", "groundMarker.region_12850=[]", "groundMarker.region_1=[]", "groundMarker.notes=private",
			"npcindicators.tagstyle_123=hull", "unpottedreminder.alertMessage=Pot up!", "grounditems.highValuePrice=100000", "grounditems.webhook=https://x")) {
			var kv = p.split("=", 2);
			cfg.put(kv[0], kv[1]);
		}
		var rl = groups(cfg);
		var all = rl.toString();
		for (var bad : List.of("6c3e", "alice", "Zezima", "sec.*", "carol", "Dave", "x.*", "hunter2", "private", "https://x", "region_1="))
			assertFalse(bad + " in " + all, all.contains(bad));
		for (var good : List.of("party.statusOverlayHealth", "chatfilter.filterType", "chatfade.fontType", "thrallhelper.thrallEnabled", "groundMarker.region_12850",
			"npcindicators.tagstyle_123", "unpottedreminder.alertMessage", "grounditems.highValuePrice")) assertTrue(good, rl.containsKey(good));
		// Every key recorded is one the allow-list names.
		for (var k : rl.keySet()) if (k.contains(".")) {
			var g = k.substring(0, k.indexOf('.'));
			var allow = "runelite".equals(g) ? SceneTape.RUNELITE_KEYS : SceneTape.KEYS.get(g);
			assertTrue(k, allow != null && allow.matcher(k.substring(g.length() + 1)).matches());
		}
	}

	@Test public void absoluteXpMergesPerSkillSoACutsFirstFrameHasEverySkill() {
		Map<String, Object> st = new HashMap<>();
		SceneTape.into(st, new Object[]{0L, 0, null, null, null, new HashMap<>(Map.of("xa", List.of(0, 100, 3, 1154, 5, 0))), 0});
		SceneTape.into(st, new Object[]{1L, 0, null, null, null, new HashMap<>(Map.of("xa", List.of(3, 1200))), 0});
		SceneTape.into(st, new Object[]{2L, 0, null, null, null, new HashMap<>(Map.of("inv", new int[0])), 0});
		assertEquals(List.of(0, 100, 3, 1200, 5, 0), st.get("xa"));
		assertTrue(SceneTape.BASE_VARS.containsAll(List.of(4702, 357, 2668, 5432, 5424, 9540, 6385, 6442, 6443, 6444, 6445, 6446, 6100, 25)));
	}

	@Test public void chatKeepsColourAndIconTagsOnly() {
		assertEquals("<col=ff0000>Red</col> <img=2>Iron us", SceneTape.tags("<col=ff0000>Red</col> <img=2>Iron <u=000000>u</u><shad=0>s</shad>"));
		assertEquals("plain", SceneTape.tags("<b>plain</b><br>"));
	}

	@Test public void coxQolTimerMessagesAreKeptAsAFactNotALine() {
		var t = new SceneTape();
		t.coxTimer("<col=ef20ff>Inviting party...</col>");
		assertEquals(1, t.cxtSaid);
		t.coxTimer("Some chatter");
		assertEquals("other lines leave it", 1, t.cxtSaid);
		t.coxTimer("Bob decided to start the raid without you. Sorry.");
		assertEquals(0, t.cxtSaid);
		t.coxTimer("Your party has entered the dungeons! Come and join them now.");
		assertEquals(1, t.cxtSaid);
		t.coxTimer("<col=ef20ff>The raid has begun!</col>");
		assertEquals(0, t.cxtSaid);
		// Folded like any HUD field, so a key frame carries the last one.
		Map<String, Object> st = new HashMap<>();
		SceneTape.into(st, new Object[]{0L, 0, null, null, null, new HashMap<>(Map.of("cxt", new long[]{5L, 1})), 0});
		SceneTape.into(st, new Object[]{1L, 0, null, null, null, new HashMap<>(Map.of("inv", new int[0])), 0});
		assertArrayEquals(new long[]{5L, 1}, (long[]) st.get("cxt"));
	}

	@Test public void gameStateStepsAnimationLoadsDeathsAndAgilityGates() {
		var t = new SceneTape();
		// A hop: HOPPING, LOADING, LOGGED_IN; a logout: LOGIN_SCREEN. Each step away from LOGGED_IN counts once.
		for (var gs : new GameState[]{GameState.HOPPING, GameState.LOADING, GameState.LOGGED_IN, GameState.LOADING, GameState.LOGGED_IN, GameState.LOGIN_SCREEN}) t.gameState(gs);
		assertArrayEquals(new int[]{4, 1, 1}, t.gsn);
		t.madeAnimation(11700);
		t.madeAnimation(808);
		t.madeAnimation(11700);
		assertEquals("only 11700 counts", 2, t.pan);
		// Deaths: NPCs only, by their key.
		t.died(TapeRig.fake(NPC.class, Map.of("getIndex", 12)));
		t.died(TapeRig.fake(Player.class, Map.of("getId", 3)));
		assertEquals(List.of("n12"), t.ad);
		t.fresh();
		assertTrue("a tick's own", t.ad.isEmpty());
		// The gates: quests by their status script, then the varbits.
		Map<String, Object> m = new HashMap<>();
		m.put("getVarbitValue", (TapeRig.Fn) a -> (Integer) a[0] == 15720 ? 1 : (Integer) a[0] == 4441 ? 2 : 0);
		m.put("getIntStack", new int[]{2});
		var gates = SceneTape.agilityGates(TapeRig.fake(Client.class, m));
		assertArrayEquals(new int[]{1, 1, 1, 0, 2, 0}, gates);
		// The Sepulchre's projectile switch and colour go with the group.
		assertTrue(SceneTape.KEYS.get("agility").matcher("highlightSepulchreNpcs").matches());
		assertTrue(SceneTape.KEYS.get("agility").matcher("sepulchreHighlightColor").matches());
	}
}
