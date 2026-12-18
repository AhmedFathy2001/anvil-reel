package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.junit.Test;

public class SceneTapeTest {
	static Object[] frame(long ms, String... keys) {
		var acts = new ArrayList<Object[]>();
		for (var k : keys) acts.add(new Object[]{k, -1, 128, 256, 0, -1, 808, -1, -1, -1});
		return new Object[]{ms, 0, acts, new ArrayList<>(), new ArrayList<>()};
	}

	@Test public void cutsTheWindowWithLooksOfWhoIsInIt() throws IOException {
		var t = new SceneTape();
		t.frames.add(frame(1_000, "me", "p7"));
		t.frames.add(frame(2_000, "me"));
		t.frames.add(frame(3_000, "me", "n3"));
		t.looks.put("me", new int[]{1, 2});
		t.looks.put("p7", new int[]{3});
		var gz = t.cut(1_500, 3_000, new Gson(), true);
		var o = TapeReader.read(gz);
		assertEquals(1, o.get("v").getAsInt());
		assertEquals(2, o.getAsJsonArray("frames").size());
		assertEquals(2000, o.getAsJsonArray("frames").get(0).getAsJsonArray().get(0).getAsLong());
		assertTrue(o.getAsJsonObject("looks").has("me"));
		assertFalse(o.getAsJsonObject("looks").has("p7"));
		assertNull(t.cut(5_000, 6_000, new Gson(), true));
	}

	@Test public void aLiveBatchCarriesTheWholeHudOnlyWhenAsked() throws IOException {
		var t = new SceneTape();
		var f1 = Arrays.copyOf(frame(1_000, "me"), 6);
		f1[5] = new HashMap<>(Map.of("pray", 4));
		t.frames.add(f1);
		t.frames.add(frame(2_000, "me"));
		var gson = new Gson();
		var lean = TapeReader.read(t.cut(1_500, 3_000, gson, false)).getAsJsonArray("frames").get(0).getAsJsonArray();
		assertTrue(lean.size() < 6 || lean.get(5).isJsonNull());
		var key = TapeReader.read(t.cut(1_500, 3_000, gson, true)).getAsJsonArray("frames").get(0).getAsJsonArray();
		assertEquals(4, key.get(5).getAsJsonObject().get("pray").getAsInt());
	}

	@Test public void aLookChangedMidTapeTravelsUnderItsOwnRef() throws IOException {
		var t = new SceneTape();
		var f = frame(1_000, "p7");
		var a = Arrays.copyOf(((List<Object[]>) f[2]).get(0), 11);
		a[10] = "p7~1";
		((List<Object[]>) f[2]).set(0, a);
		t.frames.add(frame(500, "p7"));
		t.frames.add(f);
		t.looks.put("p7", new int[]{1});
		t.looks.put("p7~1", new int[]{2});
		var gz = t.cut(0, 2_000, new Gson(), true);
		var lk = TapeReader.read(gz).getAsJsonObject("looks");
		assertTrue(lk.has("p7"));
		assertTrue(lk.has("p7~1"));
	}

	@Test public void chatAndGameCycleRideTheirOwnTickOnly() throws IOException {
		var t = new SceneTape();
		var f1 = Arrays.copyOf(frame(1_000, "me"), 7);
		f1[5] = new HashMap<>(Map.of("chat", List.of(new Object[]{2, "a", "hi"}), "pray", 4));
		f1[6] = 77;
		var f2 = Arrays.copyOf(frame(2_000, "me"), 7);
		f2[6] = 79;
		t.frames.add(f1);
		t.frames.add(f2);
		var fs = frames(t, 1_500, 3_000);
		var first = fs.get(0).getAsJsonArray();
		assertEquals(79, first.get(6).getAsInt());
		assertFalse(first.get(5).getAsJsonObject().has("chat"));
		assertEquals(4, first.get(5).getAsJsonObject().get("pray").getAsInt());
	}

	@Test public void otherPlayersTextAndEveryChatLineGoAsShown() throws IOException {
		var f = frame(1_000, "me", "p7");
		var acts = (List<Object[]>) f[2];
		acts.set(1, Arrays.copyOf(acts.get(1), 16));
		acts.get(1)[15] = "theirs";
		f = Arrays.copyOf(f, 7);
		f[5] = new HashMap<>(Map.of("chat", List.of(new Object[]{0, "", "Oh dear, you are dead!"}, new Object[]{3, "Zezima", "gf"})));
		var t = new SceneTape();
		t.frames.add(f);
		var first = frames(t, 500, 2_000).get(0).getAsJsonArray();
		assertEquals("theirs", first.get(2).getAsJsonArray().get(1).getAsJsonArray().get(15).getAsString());
		var chat = first.get(5).getAsJsonObject().getAsJsonArray("chat");
		assertEquals(2, chat.size());
		assertEquals("Zezima", chat.get(1).getAsJsonArray().get(1).getAsString());
	}

	static JsonArray frames(SceneTape t, long from, long to) throws IOException {
		var gz = t.cut(from, to, new Gson(), true);
		return TapeReader.read(gz).getAsJsonArray("frames");
	}

	static Object[] ui(long ms, Map<String, Object> d) {
		var f = frame(ms, "me");
		return d.isEmpty() ? f : new Object[]{f[0], f[1], f[2], f[3], f[4], d};
	}

	@Test public void uiOnlyOnChangedTicksAndEachCutStartsWhole() throws IOException {
		var t = new SceneTape();
		var a = t.diff(Map.of("inv", new int[]{4151, 1}, "pray", 0));
		assertEquals(2, a.size());
		assertTrue(t.diff(Map.of("inv", new int[]{4151, 1}, "pray", 0)).isEmpty());
		var c = t.diff(Map.of("inv", new int[]{4151, 1}, "pray", 4));
		assertEquals(Set.of("pray"), c.keySet());
		c.put("xp", List.of(0, 40));
		t.frames.add(ui(1_000, a));
		t.frames.add(ui(2_000, Map.of()));
		t.frames.add(ui(3_000, c));
		t.frames.add(ui(4_000, Map.of()));
		var fs = frames(t, 0, 5_000);
		// Tape v2: every frame has all 7 parts; a tick with no change has ui null.
		assertEquals(7, fs.get(0).getAsJsonArray().size());
		assertTrue(fs.get(1).getAsJsonArray().get(5).isJsonNull());
		assertEquals(40, fs.get(2).getAsJsonArray().get(5).getAsJsonObject().getAsJsonArray("xp").get(1).getAsInt());
		var first = frames(t, 3_500, 5_000).get(0).getAsJsonArray().get(5).getAsJsonObject();
		assertEquals(4151, first.getAsJsonArray("inv").get(0).getAsInt());
		assertEquals(4, first.get("pray").getAsInt());
		assertFalse(first.has("xp"));
		t.frames.pollFirst();
		t.base.putAll(a);
		assertEquals(4151, frames(t, 1_500, 2_500).get(0).getAsJsonArray().get(5).getAsJsonObject().getAsJsonArray("inv").get(0).getAsInt());
		assertEquals(5, t.frames.peekFirst().length);
	}

	static net.runelite.api.Actor actor(int[] at) {
		return (net.runelite.api.Actor) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.NPC.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getLocalLocation": return new net.runelite.api.coords.LocalPoint(at[0], at[1], -1);
				case "getCurrentOrientation": return at[2];
				case "getPoseAnimation": return 819;
				case "hashCode": return System.identityHashCode(p);
				case "equals": return p == a[0];
				default: return m.getReturnType() == int.class ? 3 : null;
			}
		});
	}

	@Test public void othersBetweenTicksOnlyWhenTheyMoveAndRideTheNextFrame() throws IOException {
		var t = new SceneTape();
		int[] walker = {100, 200, 0}, idle = {300, 300, 512};
		var w = actor(walker);
		t.near = List.of(t.self = actor(new int[]{0, 0, 0}), w, actor(idle));
		t.seenAt.put(t.near.get(2), new int[]{0, 128 + 300, 256 + 300, 512, 819});
		t.others(10, 128, 256);
		var af = (List<Object>) t.af.get(0);
		assertEquals(10, af.get(0));
		assertEquals(2, af.size());
		assertArrayEquals(new int[]{1, 228, 456, 0, 819, 3, 3}, (int[]) af.get(1));
		t.others(20, 128, 256);
		assertEquals(1, t.af.size());
		walker[0] = 110;
		t.others(45, 128, 256);
		assertEquals(1, t.af.size());
		t.others(60, 128, 256);
		assertEquals(2, t.af.size());
		var f = Arrays.copyOf(frame(500, "me"), 7);
		f[5] = new HashMap<>(Map.of("af", t.af, "snd", List.of(new int[]{2266, 0, 0, -1, -1, 0}), "pray", 1));
		t.frames.add(f);
		t.frames.add(frame(1_000, "me"));
		assertEquals(2, frames(t, 0, 2_000).get(0).getAsJsonArray().get(5).getAsJsonObject().getAsJsonArray("af").size());
		var ui = frames(t, 800, 2_000).get(0).getAsJsonArray().get(5).getAsJsonObject();
		assertFalse(ui.has("af"));
		assertFalse(ui.has("snd"));
	}

	@Test public void clientFramesGoAsChangedFieldsWithTheirOwnFrameTimes() {
		var t = new SceneTape();
		int[] a = {100, 200, 512, 1000, 2000, -300, 10, 20, 5, 3000, 4000, 1024, 808, 2};
		t.mv(a, 1_234_000, 16_700_000);
		// Version, then the first frame whole (every field not 0, field 8 never: the times stand for it), at 12.3 ms after the tick, 167 (0.1 ms) long.
		assertEquals(List.of(2, 0x3eff, 12, 167, 100, 200, 512, 1000, 2000, -300, 10, 20, 3000, 4000, 1024, 808, 2), t.mv);
		int[] b = a.clone();
		b[0] = 104;
		b[13] = 3;
		t.mv(b, 2_900_000, 16_600_000);
		// The next: only what changed, as the change.
		assertEquals(List.of(1 | 1 << 13, 29, 166, 4, 1), t.mv.subList(17, t.mv.size()));
		// A new tick starts again from 0 (a cut may begin on it).
		t.fresh();
		t.mv(b, 100_000, 99_000_000_000L);
		assertEquals(List.of(2, 0x3eff, 1, 9999, 104), t.mv.subList(0, 5));
	}

	@Test public void anInstanceTemplateGoesOnlyWhenItChanges() {
		var t = new SceneTape();
		java.util.function.IntFunction<Object> it = b -> new Object[]{b, 5000, new Object[]{new int[169], new int[169], new int[169], new int[169]}};
		assertTrue(t.diff(Map.of("it", it.apply(6400))).containsKey("it"));
		assertTrue(t.diff(Map.of("it", it.apply(6400))).isEmpty());
		assertTrue(t.diff(Map.of("it", it.apply(6464))).containsKey("it"));
		assertEquals(0, t.diff(Map.of("it", 0)).get("it"));
	}

	/** A widget of group g: a layer at 10,10 (or a box when it has no children) holding the given children as nested ones. */
	static net.runelite.api.widgets.Widget widget(int g, net.runelite.api.widgets.Widget... nested) {
		return (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return g << 16;
				case "getType": return nested.length > 0 ? 0 : 3;
				case "getCanvasLocation": return new net.runelite.api.Point(10, 10);
				case "getWidth": case "getHeight": return 5;
				case "getNestedChildren": return nested;
				case "getText": return "";
				case "getSpriteId": case "getItemId": return -1;
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
	}

	/** A collection log item (621) the player hasn't obtained: faded by its opacity, sent last; an obtained one as before. */
	@Test public void anItemsOpacityGoesLastWhenItIsntZero() {
		java.util.function.IntFunction<net.runelite.api.widgets.Widget> item = op -> (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return 621 << 16 | 37;
				case "getType": return 5;
				case "getCanvasLocation": return new net.runelite.api.Point(40, 50);
				case "getWidth": return 36;
				case "getHeight": return 32;
				case "getText": return "";
				case "getSpriteId": return -1;
				case "getItemId": return 20997;
				case "getItemQuantity": return 1;
				case "getItemQuantityMode": return 2;
				case "getOpacity": return op;
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
		for (int op : new int[]{0, 175}) {
			var u = new LinkedHashMap<String, Object>();
			u.put("sl", new ArrayList<int[]>());
			SceneTape.walk(item.apply(op), u, 0, 1 << 20, 0, 1 << 20, -1, -1);
			var l = (List<?>) u.get("w621");
			assertArrayEquals(op == 0 ? new int[]{2, 40, 50, 20997, 1, 2} : new int[]{2, 40, 50, 20997, 1, 2, 175}, (int[]) l.get(0));
		}
	}

	@Test public void anInterfaceInsideAnotherIsMarkedWhereTheClientDrawsIt() {
		var u = new LinkedHashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		SceneTape.walk(widget(161, widget(174)), u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		var top = (List<?>) u.get("w161");
		assertArrayEquals(new int[]{6, 174}, (int[]) top.get(top.size() - 1));
		assertEquals(1, ((List<?>) u.get("w174")).size());
	}

	/**
	 * A spell's tooltip: the script remakes its box and text each client cycle, so at the frame's walk they have no canvas
	 * place yet (-1, -1). They go where their layer (here at 700, 250, scrolled down 20) puts them; a static part the client
	 * didn't draw (a closed tab) stays out.
	 */
	@Test public void partsAScriptJustMadeGoWhereTheirLayerPutsThem() {
		var made = (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return 218 << 16 | 210;
				case "getType": return 4;
				case "getIndex": return 1;
				case "getCanvasLocation": return new net.runelite.api.Point(-1, -1);
				case "getRelativeX": return 6;
				case "getRelativeY": return 40;
				case "getWidth": return 170;
				case "getHeight": return 14;
				case "getText": return "Level 94: Vengeance";
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
		var at = new net.runelite.api.Point(700, 250);
		var layer = (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return 218 << 16 | 210;
				case "getCanvasLocation": return at;
				case "getWidth": case "getHeight": return 300;
				case "getScrollY": return 20;
				case "getDynamicChildren": return new net.runelite.api.widgets.Widget[]{made, node(218, -1, -1)};
				case "getText": return "";
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
		var u = new LinkedHashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		SceneTape.walk(layer, u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		var l = (List<?>) u.get("w218");
		assertEquals(1, l.size());
		var text = (List<?>) l.get(0);
		assertEquals(List.of(1, 706, 270), text.subList(0, 3));
		assertEquals("Level 94: Vengeance", text.get(10));
	}

	/** The bank PIN open: the tape says only that (pin true), nothing of its interface (its digits, layout, the entered count). */
	@Test public void theBankPinGoesOnlyAsOpen() {
		var digit = (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return 213 << 16 | 16;
				case "getType": return 4;
				case "getCanvasLocation": return new net.runelite.api.Point(300, 200);
				case "getWidth": case "getHeight": return 20;
				case "getText": return "7";
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
		var pin = node(213, 100, 100, digit, node(213, 120, 120));
		var roots = new net.runelite.api.widgets.Widget[]{node(161, 0, 0, node(161, 5, 5)), pin};
		var c = (net.runelite.api.Client) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.Client.class},
			(p, m, a) -> m.getName().equals("getWidgetRoots") ? roots : m.getName().equals("getWidget") && a.length == 2 && (int) a[0] == 213 ? pin : null);
		var u = SceneTape.ui(c, Map.of());
		assertEquals(true, u.get("pin"));
		assertFalse(u.containsKey("w213"));
		assertArrayEquals(new Object[]{161}, (Object[]) u.get("wo"));
		var json = new Gson().toJson(u);
		assertFalse(json, json.contains("213") || json.contains("\"7\"") || json.contains("300"));
		var shut = (net.runelite.api.Client) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.Client.class},
			(p, m, a) -> m.getName().equals("getWidgetRoots") ? new net.runelite.api.widgets.Widget[]{roots[0]} : null);
		assertEquals(false, SceneTape.ui(shut, u).get("pin"));
	}

	/** The mouse button held goes with the menu state, as it changes: a press (an item held, not yet dragged) and its release. */
	@Test public void theMouseButtonHeldGoesAsItChanges() throws Exception {
		var rig = new TapeRig(0, 0, 1, 1, 10);
		var t = new SceneTape();
		long now = 1000;
		rig.now = now;
		t.tick(rig.client, rig.cm, rig.ib, now);
		rig.button = 1;
		t.frame(rig.client, now += 20);
		rig.button = 0;
		t.frame(rig.client, now += 20);
		t.tick(rig.client, rig.cm, rig.ib, now += 600);
		var ix = (List<Object[]>) ((Map<String, Object>) t.frames.peekLast()[5]).get("ix");
		var held = ix.stream().map(e -> ((Object[]) e[1])[5]).toArray();
		assertArrayEquals(new Object[]{1, 0}, held);
	}

	/** RuneLite's own sprites (Bank Tags' tab backgrounds and buttons, negative ids) are recorded; no sprite (-1) is not. */
	@Test public void runeliteSpritesAreRecorded() {
		var u = new HashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		SceneTape.walk(node(12, 0, 0, sprite(12, 5, 6, -201), sprite(12, 5, 46, -1), sprite(12, 5, 86, 1077)), u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		var ids = ((List<?>) u.get("w12")).stream().map(e -> ((int[]) e)[5]).toArray();
		assertArrayEquals(new Object[]{-201, 1077}, ids);
	}

	/** Be right back: a hidden tick carries nobody and nothing but brb; the first shown again carries the whole HUD (brb 0 with it). */
	@Test public void hiddenTicksCarryNothingAndTheNextIsWhole() throws Exception {
		var rig = new TapeRig(3, 2, 1, 4, 10);
		var t = new SceneTape();
		long now = 1000;
		t.tick(rig.client, rig.cm, rig.ib, now);
		t.chat(net.runelite.api.ChatMessageType.PUBLICCHAT, "a", "secret");
		t.brb(true);
		assertTrue(t.hid());
		t.tick(rig.client, rig.cm, rig.ib, now += 600);
		// Gathered after the last hidden tick, before it shows again: gone too.
		t.chat(net.runelite.api.ChatMessageType.PUBLICCHAT, "a", "late secret");
		t.click(true, 5, 5, now);
		var hid = t.frames.peekLast();
		assertTrue(((List<?>) hid[2]).isEmpty() && ((List<?>) hid[3]).isEmpty());
		assertEquals(Map.of("brb", 1), hid[5]);
		t.brb(false);
		// No OBS clip for a minute after: its video would show the hidden time.
		assertTrue(t.hid());
		t.tick(rig.client, rig.cm, rig.ib, now += 600);
		var back = (Map<String, Object>) t.frames.peekLast()[5];
		assertEquals(0, back.get("brb"));
		assertTrue(back.containsKey("inv") && back.containsKey("rl") && back.containsKey("cam"));
		assertFalse(back.containsKey("click") || back.containsKey("chat"));
		assertFalse(new Gson().toJson(frames(t, 0, now + 1)).contains("secret"));
	}

	/** Private messages never go: not their chat lines (sent, received, logins), nor the split PM layer (163). */
	@Test public void privateMessagesNeverGo() {
		var t = new SceneTape();
		for (var c : new net.runelite.api.ChatMessageType[]{net.runelite.api.ChatMessageType.PRIVATECHAT, net.runelite.api.ChatMessageType.PRIVATECHATOUT, net.runelite.api.ChatMessageType.MODPRIVATECHAT, net.runelite.api.ChatMessageType.LOGINLOGOUTNOTIFICATION})
			t.chat(c, "Zezima", "pm");
		t.chat(net.runelite.api.ChatMessageType.PUBLICCHAT, "Zezima", "hi");
		assertEquals(1, t.chat.size());
		var u = new HashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		SceneTape.walk(node(163, 0, 0, sprite(163, 5, 6, 1077)), u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		assertFalse(u.containsKey("w163"));
		// Nor the chatbox's lines (0xa20039), where private messages show with split chat off: chat goes as its own list.
		var lines = node(162, 0, 0, sprite(162, 5, 6, 1077));
		var w = (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class},
			(p, m, a) -> m.getName().equals("getId") ? 0xa20039 : m.invoke(lines, a));
		SceneTape.walk(w, u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		assertFalse(u.containsKey("w162"));
	}

	/** World Hider on: no world number in any text (as XXX); the world switcher (69) still goes, as World Hider leaves it. */
	@Test public void worldHiderHidesEveryWorldNumber() {
		try {
			SceneTape.hw = true;
			assertEquals("World XXX", SceneTape.hide("World 302"));
			assertEquals("WXXX", SceneTape.hide("W420"));
			assertEquals("Wave 302 and W12345", SceneTape.hide("Wave 302 and W12345"));
			// Any case, any spacing; nothing to hide in no text (overhead text, info boxes, menus all go through it).
			assertEquals("world XXX, wXXX, WorldXXX", SceneTape.hide("world 302, w330, World  465".replace("World  465", "World465")));
			assertNull(SceneTape.hide(null));
			var u = new HashMap<String, Object>();
			u.put("sl", new ArrayList<int[]>());
			SceneTape.walk(node(69, 0, 0, sprite(69, 5, 6, 1077)), u, 0, 1 << 20, 0, 1 << 20, -1, -1);
			assertTrue(u.containsKey("w69"));
			var t = new SceneTape();
			t.chat(net.runelite.api.ChatMessageType.GAMEMESSAGE, "", "Your friend is on World 330.");
			assertEquals("Your friend is on World XXX.", t.chat.get(0)[2]);
		} finally {
			SceneTape.hw = false;
		}
		assertEquals("World 302", SceneTape.hide("World 302"));
	}

	static net.runelite.api.widgets.Widget sprite(int g, int x, int y, int id) {
		var n = node(g, x, y);
		return (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class},
			(p, m, a) -> m.getName().equals("getSpriteId") ? id : m.invoke(n, a));
	}

	/** A layer (or, with no children, a sprite) of group g at x,y holding the given static children. */
	static net.runelite.api.widgets.Widget node(int g, int x, int y, net.runelite.api.widgets.Widget... kids) {
		var at = new net.runelite.api.Point(x, y);
		return (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return g << 16;
				case "getType": return kids.length > 0 ? 0 : 5;
				case "getCanvasLocation": return at;
				case "getWidth": case "getHeight": return kids.length > 0 ? 1000 : 32;
				case "getStaticChildren": return kids;
				case "getIndex": return -1;
				case "getSpriteId": return 170;
				case "getText": return "";
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
	}

	/**
	 * The per-frame walk on a big interface (40 open interfaces of 50 parts each, 2,000 widgets, more than a bank
	 * and a full HUD show): its time, measured through reflection proxies (which make every widget call far
	 * slower than the client's own), so the real cost is lower still.
	 */
	@Test public void walkingABigInterfaceIsCheap() {
		var roots = new net.runelite.api.widgets.Widget[40];
		for (int g = 0; g < roots.length; g++) {
			var kids = new net.runelite.api.widgets.Widget[50];
			for (int i = 0; i < kids.length; i++) kids[i] = node(g + 100, i * 3, g * 10);
			roots[g] = node(g + 100, 0, 0, kids);
		}
		var c = (net.runelite.api.Client) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.Client.class},
			(p, m, a) -> m.getName().equals("getWidgetRoots") ? roots : null);
		for (int i = 0; i < 50; i++) SceneTape.ui(c, Map.of());
		long t = System.nanoTime();
		int n = 200;
		Map<String, Object> u = null;
		for (int i = 0; i < n; i++) u = SceneTape.ui(c, Map.of());
		double ms = (System.nanoTime() - t) / 1e6 / n;
		System.out.printf("SceneTape.ui: %.3f ms a walk of 2,040 widgets%n", ms);
		assertEquals(50, ((List<?>) u.get("w100")).size());
		assertTrue("walk took " + ms + " ms", ms < 5);
	}

	static <T> T fake(Class<T> c, java.util.function.Function<String, Object> f) {
		return c.cast(java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{c}, (p, m, a) -> {
			if (m.getName().equals("hashCode")) return System.identityHashCode(p);
			if (m.getName().equals("equals")) return p == a[0];
			return f.apply(m.getName());
		}));
	}

	@Test public void scenerysAnimationGoesOnlyWhenItChanges() {
		var t = new SceneTape();
		int[] anim = {-1}, frame = {0};
		var dyn = fake(net.runelite.api.DynamicObject.class, n -> n.equals("getAnimFrame") ? frame[0]
			: n.equals("getAnimation") ? anim[0] < 0 ? null : fake(net.runelite.api.Animation.class, k -> k.equals("getId") ? anim[0] : null) : null);
		var olm = fake(net.runelite.api.GameObject.class, n -> n.equals("getRenderable") ? dyn : null);
		var still = fake(net.runelite.api.GameObject.class, n -> null);
		t.locs.put(olm, new int[]{29881, 3238, 5738, 0, 10});
		t.locs.put(still, new int[]{1, 3240, 5738, 0, 10});
		assertEquals(List.of(), t.la());
		anim[0] = 7345;
		frame[0] = 3;
		assertEquals(List.of(3238, 5738, 0, 7345, 3), t.la());
		frame[0] = 9;
		assertEquals(List.of(), t.la());
		anim[0] = 7347;
		frame[0] = 0;
		assertEquals(List.of(3238, 5738, 0, 7347, 0), t.la());
		anim[0] = -1;
		assertEquals(List.of(3238, 5738, 0, -1, 0), t.la());
		anim[0] = 7345;
		t.loaded();
		t.locs.put(olm, new int[]{29881, 3238, 5738, 0, 10});
		assertEquals(List.of(3238, 5738, 0, 7345, 0), t.la());
	}
	/** Every interface ever open stays in the walk as an empty list: a tick taking a frame's walk still sees each one close. */
	@Test public void anInterfaceThatClosedStaysAnEmptyList() {
		var roots = new net.runelite.api.widgets.Widget[]{node(161, 0, 0, node(161, 5, 5))};
		var c = (net.runelite.api.Client) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.Client.class},
			(p, m, a) -> m.getName().equals("getWidgetRoots") ? roots : null);
		var u = SceneTape.ui(c, new HashMap<>(Map.of("w12", List.of(new int[]{0}), "w15", List.of())));
		assertEquals(List.of(), u.get("w12"));
		assertEquals(List.of(), u.get("w15"));
		assertEquals(List.of(), SceneTape.ui(c, u).get("w12"));
	}

	static net.runelite.api.NpcOverrides npcOverrides(int[] models, short[] colours, short[] textures, boolean local) {
		return (net.runelite.api.NpcOverrides) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.NpcOverrides.class},
			(p, m, a) -> { switch (m.getName()) { case "getModelIds": return models; case "getColorToReplaceWith": return colours; case "getTextureToReplaceWith": return textures; case "useLocalPlayer": return local; default: return null; } });
	}

	/** The models the server put on an NPC (a Royal Titan on its block) go as they are; none, or an empty override, goes as null. */
	@Test public void npcModelOverridesGoAsTheyAre() {
		assertNull(SceneTape.overrides(null));
		assertNull(SceneTape.overrides(npcOverrides(null, null, null, false)));
		var o = SceneTape.overrides(npcOverrides(new int[]{55938, 55940}, new short[]{12}, null, false));
		assertArrayEquals(new int[]{55938, 55940}, (int[]) o[0]);
		assertArrayEquals(new short[]{12}, (short[]) o[1]);
		assertNull(o[2]);
		assertEquals(0, o[3]);
		assertEquals(1, SceneTape.overrides(npcOverrides(null, null, null, true))[3]);
	}

	@Test public void clearingDropsTheClientsActors() {
		var t = new SceneTape();
		var a = fake(net.runelite.api.NPC.class, n -> null);
		t.seenAt.put(a, new int[5]);
		t.near.add(a);
		t.self = (net.runelite.api.Actor) a;
		t.clear();
		assertTrue(t.seenAt.isEmpty());
		assertTrue(t.near.isEmpty());
		assertNull(t.self);
	}

	static net.runelite.api.SpritePixels spritePixels(int w, int h, int[] px) {
		return (net.runelite.api.SpritePixels) java.lang.reflect.Proxy.newProxyInstance(SceneTapeTest.class.getClassLoader(), new Class[]{net.runelite.api.SpritePixels.class},
			(p, m, a) -> { switch (m.getName()) { case "getWidth": return w; case "getHeight": return h; case "getPixels": return px; case "hashCode": return System.identityHashCode(p); case "equals": return p == a[0]; default: return null; } });
	}

	/** A plugin's own sprites (Nexus Map's world map, ids below -1) go by reference, the PNG kept hashing as the site hashes it; cache sprites don't. */
	@Test public void pluginSpritesGoByReferenceWithTheirPixels() throws Exception {
		var t = new SceneTape();
		var map = spritePixels(3, 2, new int[]{0, 0x112233, 0x445566, 0xffffff, 0, 0x010203});
		var crest = spritePixels(1, 1, new int[]{0x7f0000});
		var ov = Map.of(-18200, map, -18100, crest);
		Map<String, Object> u = new HashMap<>();
		u.put("w17", List.of(new int[]{0, 93, 65, 478, 272, -18200, 0, 0}, new int[]{0, 10, 10, 50, 41, -18100, 0, 0}, new int[]{0, 0, 0, 16, 16, 1217, 0, 0},
			new int[]{0, 0, 0, 16, 16, -18999, 0, 0}, List.of(1, 0, 0, 1, 1, 494, 0, 0, 0, 0, "Portal Nexus")));
		u.put("w12", List.of(new int[]{0, 0, 0, 39, 40, -18200, 0, 0}));
		var w = t.pluginSprites(u, ov);
		assertEquals(Set.of("-18200", "-18100"), w.keySet());
		var h = (String) ((Map<?, ?>) w.get("-18200")).get("$img");
		assertEquals(TapeWriter.imageHash(3, 2, new int[]{0, 0xff112233, 0xff445566, 0xffffffff, 0, 0xff010203}), h);
		var img = javax.imageio.ImageIO.read(new ByteArrayInputStream(t.asset("img", h)));
		assertEquals(3, img.getWidth());
		var back = img.getRGB(0, 0, 3, 2, null, 0, 3);
		assertEquals(h, TapeWriter.imageHash(3, 2, back));
		// Hashed once per image; nothing shown, nothing named; no overrides at all, none.
		assertSame(h, ((Map<?, ?>) t.pluginSprites(u, ov).get("-18200")).get("$img"));
		assertTrue(t.pluginSprites(Map.of("w17", List.of()), ov).isEmpty());
		assertTrue(t.pluginSprites(u, null).isEmpty());
		// Too big to send: still named (so the site knows what it lacks), no PNG kept.
		var big = spritePixels(SceneTape.PSPRITE_W + 1, 1, new int[SceneTape.PSPRITE_W + 1]);
		var hb = (String) ((Map<?, ?>) t.pluginSprites(Map.of("w17", List.of(new int[]{0, 0, 0, 1, 1, -5, 0, 0})), Map.of(-5, big)).get("-5")).get("$img");
		assertNull(t.asset("img", hb));
	}
}
