package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.util.*;
import java.util.function.Supplier;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import org.junit.Test;

/** The tape's group and fight fields: grp (party and instance hashes), ph (boss phases), and a key frame's whole HUD. */
public class TapeFieldsTest {
	static List<JsonArray> record(SceneTape t, TapeRig rig, int ticks, boolean full) throws Exception {
		t.live = true;
		long now = 1_000_000;
		var out = new ArrayList<JsonArray>();
		for (int i = 1; i <= ticks; i++) {
			rig.now = now;
			rig.events(t, 0, 0);
			now += 600;
			t.tick(rig.client, rig.cm, rig.ib, now);
		}
		for (var f : TapeReader.read(t.cut(now - 30 * 600, now, new Gson(), full)).getAsJsonArray("frames")) out.add(f.getAsJsonArray());
		return out;
	}

	static JsonObject hud(JsonArray f) { return f.size() > 5 && f.get(5).isJsonObject() ? f.get(5).getAsJsonObject() : new JsonObject(); }

	@Test
	public void aKeyFrameCarriesGearNamesAndGroupEvenWhenNoneChanged() throws Exception {
		var t = new SceneTape();
		var frames = record(t, new TapeRig(8, 4, 3, 5, 50), 80, true);
		var key = hud(frames.get(0));
		// The worn container (ammo, ring and all 14 slots), not only on a change: our own gear never changed in 80 ticks.
		assertTrue("eq in the key frame", key.has("eq"));
		assertEquals(28, key.getAsJsonArray("eq").size());
		for (int i = 1; i < frames.size(); i++) assertFalse("eq only on change after it", hud(frames.get(i)).has("eq"));
		// Player Indicators is on by default: each drawn player's name in the key frame.
		assertTrue("pi in the key frame", key.has("pi") && key.getAsJsonObject("pi").size() > 1);
		// In an instance, not in a party: an instance hash only.
		var grp = key.getAsJsonArray("grp");
		assertEquals("", grp.get(0).getAsString());
		assertTrue(grp.get(1).getAsString().matches("[0-9a-f]{16}"));
		// A cut that isn't a key frame starts with only what changed.
		var later = record(new SceneTape(), new TapeRig(8, 4, 3, 5, 50), 80, false);
		assertFalse(hud(later.get(0)).has("eq"));
	}

	static net.runelite.client.party.PartyService party(long id, String passphrase) throws Exception {
		var ps = (net.runelite.client.party.PartyService) TapeRig.unsafeNew(net.runelite.client.party.PartyService.class);
		for (var f : new String[]{"partyId", "partyPassphrase", "members"}) {
			var fd = ps.getClass().getDeclaredField(f);
			fd.setAccessible(true);
			fd.set(ps, f.equals("partyId") ? (Object) id : f.equals("members") ? new ArrayList<>() : passphrase);
		}
		return ps;
	}

	/** The party's part is the hash of its shared random nonce, never of the party id (a guessable passphrase's). */
	@Test
	public void thePartyHashComesFromTheNonceNeverThePartyId() throws Exception {
		var t = new SceneTape();
		t.party = party(424242L, "cat");
		assertTrue(t.party.isInParty());
		// No nonce yet: no party part at all.
		assertEquals("", hud(record(t, new TapeRig(4, 2, 3, 5, 50), 10, true).get(0)).getAsJsonArray("grp").get(0).getAsString());
		var t2 = new SceneTape();
		t2.party = t.party;
		var n = "0123456789abcdef0123456789abcdef";
		assertTrue(t2.adopt(n));
		var got = hud(record(t2, new TapeRig(4, 2, 3, 5, 50), 10, true).get(0)).getAsJsonArray("grp").get(0).getAsString();
		assertEquals(SceneTape.grp("p" + n + "|")[0], got);
		for (var guess : new String[]{"p424242", "pcat", "p" + t.party.getPartyId()}) assertNotEquals(SceneTape.grp(guess + "|")[0], got);
	}

	/** Party members end on one nonce: the lowest heard; nothing malformed is taken. */
	@Test
	public void theLowestNonceWins() {
		var t = new SceneTape();
		assertTrue(t.adopt("f".repeat(32)));
		assertTrue(t.adopt("a".repeat(32)));
		assertFalse(t.adopt("b".repeat(32)));
		assertFalse(t.adopt("0".repeat(31)));
		assertFalse(t.adopt("G".repeat(32)));
		assertFalse(t.adopt(null));
		assertEquals("a".repeat(32), t.nonce);
	}

	/** World Hider on: no instance part (its place could narrow down the world). */
	@Test
	@SuppressWarnings("unchecked")
	public void worldHiderLeavesTheInstanceOut() throws Exception {
		try {
			var rig = new TapeRig(4, 2, 3, 5, 50);
			var f = net.runelite.client.config.ConfigManager.class.getDeclaredField("configProfile");
			f.setAccessible(true);
			var data = f.get(rig.cm);
			var pf = data.getClass().getDeclaredField("properties");
			pf.setAccessible(true);
			((Map<String, String>) pf.get(data)).put("runelite.externalPlugins", "world-hider");
			var grp = hud(record(new SceneTape(), rig, 10, true).get(0)).getAsJsonArray("grp");
			assertTrue(SceneTape.hw);
			assertEquals("", grp.get(1).getAsString());
		} finally {
			SceneTape.hw = false;
		}
	}

	@net.runelite.client.plugins.PluginDescriptor(name = "Ground Items")
	public static class OnPlugin extends net.runelite.client.plugins.Plugin {}

	@net.runelite.client.plugins.PluginDescriptor(name = "Off Plugin")
	public static class OffPlugin extends net.runelite.client.plugins.Plugin {}

	static class GroundItemsOverlay extends net.runelite.client.ui.overlay.Overlay {
		GroundItemsOverlay(net.runelite.client.plugins.Plugin p, int w, net.runelite.client.ui.overlay.OverlayPosition at) {
			super(p);
			setPosition(at);
			setBounds(new java.awt.Rectangle(0, 0, w, w));
		}

		@Override
		public java.awt.Dimension render(java.awt.Graphics2D g) { return null; }
	}

	static class LootPanel extends GroundItemsOverlay {
		LootPanel(net.runelite.client.plugins.Plugin p, int w) { super(p, w, net.runelite.client.ui.overlay.OverlayPosition.TOP_LEFT); }
	}

	/** ov: only overlays of plugins that are on and that drew; plugin and overlay names, nothing they show. */
	@Test
	@SuppressWarnings("unchecked")
	public void theOverlayListNamesOnlyWhatDrew() throws Exception {
		var om = (net.runelite.client.ui.overlay.OverlayManager) TapeRig.unsafeNew(net.runelite.client.ui.overlay.OverlayManager.class);
		var f = om.getClass().getDeclaredField("overlays");
		f.setAccessible(true);
		var list = new ArrayList<net.runelite.client.ui.overlay.Overlay>();
		f.set(om, list);
		var on = new OnPlugin();
		var off = new OffPlugin();
		var dyn = net.runelite.client.ui.overlay.OverlayPosition.DYNAMIC;
		list.add(new GroundItemsOverlay(on, 0, dyn));
		list.add(new LootPanel(on, 30));
		list.add(new LootPanel(on, 0));
		list.add(new LootPanel(off, 30));
		list.add(new GroundItemsOverlay(on, 0, dyn));
		var got = SceneTape.overlays(om, p -> p == on);
		assertEquals(List.of("Ground Items/GroundItemsOverlay", "Ground Items/LootPanel"), got);
		// At most 60, and small: a few hundred bytes gzipped even when full.
		for (int i = 0; i < 200; i++) list.add(new LootPanel(on, 5) { @Override public String getName() { return "Panel" + getBounds().hashCode() + "x" + list.size(); } });
		var full = SceneTape.overlays(om, p -> true);
		assertTrue(full.size() <= 60);
		for (var n : full) assertTrue(n.length() <= 64);
		// On the tape: whole in a key frame.
		var t = new SceneTape();
		t.overlays = () -> got;
		var key = hud(record(t, new TapeRig(4, 2, 3, 5, 50), 10, true).get(0));
		assertEquals(2, key.getAsJsonArray("ov").size());
	}

	@Test
	public void groupHashesMatchForTheSamePartyOrInstanceAndHideTheRawValue() {
		var a = SceneTape.grp("p123456789|i12613");
		var b = SceneTape.grp("p123456789|i12613");
		assertArrayEquals(a, b);
		assertNotEquals(a[0], SceneTape.grp("p987654321|")[0]);
		assertNotEquals(a[1], SceneTape.grp("|i12614")[1]);
		assertEquals("", SceneTape.grp("|")[0]);
		assertEquals("", SceneTape.grp("|")[1]);
		for (var h : a) assertFalse(((String) h).contains("12613") || ((String) h).contains("123456789"));
	}

	@Test
	public void aBossThatChangesFormSaysItsPhaseOnce() {
		var t = new SceneTape();
		t.nx = new ArrayList<>();
		int[] id = {8370};
		var m = new HashMap<String, Object>();
		m.put("getWorldLocation", new WorldPoint(3200, 3200, 0));
		m.put("getLocalLocation", new LocalPoint(64, 64, -1));
		m.put("getSpotAnims", TapeRig.fake(IterableHashTable.class, Map.of("iterator", (Supplier<Object>) () -> Collections.emptyIterator())));
		m.put("getIndex", 5);
		m.put("getId", (Supplier<Object>) () -> id[0]);
		var npc = TapeRig.fake(NPC.class, m);
		var me = TapeRig.fake(Player.class, Map.of());
		var wv = TapeRig.fake(WorldView.class, Map.of("getBaseX", 3200, "getBaseY", 3200));
		var at = new WorldPoint(3200, 3200, 0);
		// Verzik: P1, P1 again, the P1 to P2 move (not a phase), P2, P3; then an NPC with no phases.
		for (int v : new int[]{8370, 8370, 8371, 8372, 8374}) {
			id[0] = v;
			t.add(new ArrayList<>(), npc, me, at, wv, 0);
		}
		var got = new ArrayList<String>();
		for (var e : t.ph) got.add(Arrays.toString(e));
		assertEquals(List.of("[n5, 8370, 1]", "[n5, 8372, 2]", "[n5, 8374, 3]"), got);
		id[0] = 7554;
		t.add(new ArrayList<>(), npc, me, at, wv, 0);
		assertEquals(3, t.ph.size());
		// A tick's phases go with it.
		t.fresh();
		assertTrue(t.ph.isEmpty());
	}
}
