package com.anvilreel;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.widgets.Widget;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.overlay.infobox.InfoBox;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;
import net.runelite.client.ui.overlay.infobox.InfoBoxOverlay;

/**
 * A fake client for driving SceneTape the way the game does: a crowd that walks, fights and changes gear,
 * hitsplats and projectiles from all of it, interfaces open, objects and ground items coming and going.
 * The client's interfaces are java.lang.reflect.Proxy stand-ins, so every getter costs a proxy call
 * ({@link #calls} counts them; {@link #proxyNs} what one costs) that the real client's field reads don't.
 * ConfigManager and InfoBoxManager are the real classes, made without their constructors, so their lookups
 * (a config key scan per overlay plugin each tick) cost what they cost in the client.
 */
final class TapeRig {
	static long calls;
	/** Ticks of the interface's clock: one text part of group 100 shows it (a raid timer), so walks find changes. */
	static int clock;
	static final Map<String, java.lang.reflect.Method> MS = new HashMap<>();

	/** t.m(a...) on a SceneTape or a SceneTapeRef alike. */
	static Object on(Object t, String m, Object... a) {
		var md = MS.computeIfAbsent(t.getClass().getName() + "." + m + a.length, x -> {
			for (var q : t.getClass().getDeclaredMethods()) if (q.getName().equals(m) && q.getParameterCount() == a.length) { q.setAccessible(true); return q; }
			throw new IllegalArgumentException(x);
		});
		try { return md.invoke(t, a); } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); } catch (IllegalAccessException e) { throw new RuntimeException(e); }
	}

	interface Fn { Object call(Object[] a); }

	static Object zero(Class<?> t) {
		if (!t.isPrimitive()) return null;
		if (t == boolean.class) return false;
		if (t == int.class) return 0;
		if (t == long.class) return 0L;
		if (t == double.class) return 0d;
		if (t == float.class) return 0f;
		if (t == short.class) return (short) 0;
		if (t == byte.class) return (byte) 0;
		if (t == char.class) return (char) 0;
		return null;
	}

	/** A stand-in answering from m: a value, a Supplier, or an Fn of the arguments; anything else its type's zero. */
	static <T> T fake(Class<T> c, Map<String, Object> m) {
		return c.cast(Proxy.newProxyInstance(TapeRig.class.getClassLoader(), new Class[]{c}, (p, md, a) -> {
			calls++;
			var n = md.getName();
			var v = m.get(n);
			if (v == null) {
				if (n.equals("hashCode")) return System.identityHashCode(p);
				if (n.equals("equals")) return p == a[0];
				if (n.equals("toString")) return c.getSimpleName();
				if (n.equals("forEach") && m.containsKey("iterator")) {
					for (var it = (Iterator<?>) ((Supplier<?>) m.get("iterator")).get(); it.hasNext(); ) ((java.util.function.Consumer<Object>) a[0]).accept(it.next());
					return null;
				}
				return zero(md.getReturnType());
			}
			if (v instanceof Fn) return ((Fn) v).call(a);
			if (v instanceof Supplier) return ((Supplier<?>) v).get();
			return v;
		}));
	}

	static final int BX = 3200, BY = 5696;
	final Random r = new Random(7);

	/** One actor: its state, which the fakes read. */
	final class A {
		final boolean npc;
		final int idx, type;
		int x, y, lx, ly, tx, ty, orient, anim = -1, pose = 808, poseFrame, animFrame, gfx = -1, hp = -1;
		int[] eq = new int[12];
		final List<ActorSpotAnim> spots = new ArrayList<>();
		final Actor proxy;
		final String name;

		A(boolean npc, int idx, int x, int y) {
			this.npc = npc;
			this.idx = idx;
			this.type = npc ? 7550 + idx % 10 : -1;
			this.name = "Player " + idx;
			place(x, y);
			for (int i = 0; i < eq.length; i++) eq[i] = 512 + r.nextInt(20000);
			var m = new HashMap<String, Object>();
			m.put("getWorldLocation", (Supplier<Object>) () -> new WorldPoint(this.x, this.y, 0));
			m.put("getLocalLocation", (Supplier<Object>) () -> new LocalPoint(lx, ly, 0));
			m.put("getCurrentOrientation", (Supplier<Object>) () -> orient);
			m.put("getAnimation", (Supplier<Object>) () -> anim);
			m.put("getPoseAnimation", (Supplier<Object>) () -> pose);
			m.put("getPoseAnimationFrame", (Supplier<Object>) () -> poseFrame);
			m.put("getAnimationFrame", (Supplier<Object>) () -> animFrame);
			m.put("getGraphic", (Supplier<Object>) () -> gfx);
			m.put("getHealthRatio", (Supplier<Object>) () -> hp);
			m.put("getHealthScale", (Supplier<Object>) () -> hp < 0 ? -1 : 30);
			var sp = fake(IterableHashTable.class, Map.of("iterator", (Supplier<Object>) spots::iterator));
			m.put("getSpotAnims", sp);
			m.put("getSkullIcon", -1);
			m.put("getName", name);
			if (npc) {
				m.put("getIndex", idx);
				m.put("getId", type);
				proxy = fake(NPC.class, m);
			} else {
				m.put("getId", idx);
				var colors = new int[5];
				m.put("getPlayerComposition", fake(PlayerComposition.class, Map.of("getEquipmentIds", (Supplier<Object>) () -> eq, "getColors", colors)));
				proxy = fake(Player.class, m);
			}
		}

		void place(int x, int y) { this.x = tx = x; this.y = ty = y; lx = (x - BX) * 128 + 64; ly = (y - BY) * 128 + 64; }

		/** A tick: a third walk a tile, some swing (animation, a spot anim now and then), some change a piece of gear. */
		void tick() {
			if (r.nextInt(3) == 0) { tx = x + r.nextInt(3) - 1; ty = y + r.nextInt(3) - 1; }
			x = tx; y = ty;
			orient = r.nextInt(2048);
			if (r.nextInt(4) == 0) { anim = 7000 + r.nextInt(50); animFrame = 0; } else if (r.nextInt(3) == 0) anim = -1;
			hp = r.nextInt(5) == 0 ? r.nextInt(30) : hp;
			spots.clear();
			if (r.nextInt(10) == 0) spots.add(fake(ActorSpotAnim.class, Map.of("getId", 100 + r.nextInt(50), "getHeight", 92, "getStartCycle", 0, "getFrame", 1)));
			if (!npc && r.nextInt(200) == 0) eq[r.nextInt(12)] = 512 + r.nextInt(20000);
		}

		/** A client frame: drawn a little closer to where it walks. */
		void frame() {
			int gx = (tx - BX) * 128 + 64, gy = (ty - BY) * 128 + 64;
			lx += Integer.signum(gx - lx) * Math.min(Math.abs(gx - lx), 8);
			ly += Integer.signum(gy - ly) * Math.min(Math.abs(gy - ly), 8);
			poseFrame = (poseFrame + 1) % 12;
			if (anim >= 0) animFrame++;
		}
	}

	final List<A> players = new ArrayList<>(), npcs = new ArrayList<>();
	final List<Actor> playerList = new ArrayList<>(), npcList = new ArrayList<>();
	A me;
	int nextIdx = 1;
	long now;
	int frames, gc, camYaw, mouseX = 300, mouseY = 200, button;
	final int[] xp = new int[Skill.values().length], boosted = new int[xp.length], real = new int[xp.length];
	final Client client;
	final ConfigManager cm;
	final InfoBoxManager ib;
	Widget[] roots;
	/** The chat box's lines (its scroll area, null: none) and the chat icons, for the drawn chat (SceneTape.drawn). */
	Widget chatArea;
	IndexedSprite[] modIcons;
	final Map<Integer, ItemContainer> containers = new HashMap<>();
	final List<Projectile> shots = new ArrayList<>();
	final List<Integer> shotEnd = new ArrayList<>();
	final List<GameObject> locs = new ArrayList<>();
	final List<int[]> dyn = new ArrayList<>();

	TapeRig(int players, int npcs, int groups, int widgetsPerGroup, int configKeys) throws Exception {
		clock = 0;
		Arrays.fill(boosted, 99);
		Arrays.fill(real, 99);
		Arrays.fill(xp, 13_034_431);
		me = new A(false, 2047, 3250, 5750);
		this.players.add(me);
		for (int i = 1; i < players; i++) addPlayer();
		for (int i = 0; i < npcs; i++) addNpc();
		sync();
		var wv = fake(WorldView.class, Map.of(
			"players", fake(IndexedObjectSet.class, Map.of("iterator", (Supplier<Object>) playerList::iterator)),
			"npcs", fake(IndexedObjectSet.class, Map.of("iterator", (Supplier<Object>) npcList::iterator)),
			"getBaseX", BX, "getBaseY", BY, "getMapRegions", new int[]{12889, 12890, 13145, 13146},
			"isInstance", true, "getInstanceTemplateChunks", new int[4][13][13]));
		roots = tree(groups, widgetsPerGroup);
		var inv = new Item[28];
		for (int i = 0; i < inv.length; i++) inv[i] = new Item(i < 20 ? 3024 + i : -1, 1);
		var eqp = new Item[14];
		for (int i = 0; i < eqp.length; i++) eqp[i] = new Item(20000 + i, 1);
		containers.put(93, fake(ItemContainer.class, Map.of("getItems", inv)));
		containers.put(94, fake(ItemContainer.class, Map.of("getItems", eqp)));
		var prefs = fake(Preferences.class, Map.of("getSoundEffectVolume", 127, "getAreaSoundEffectVolume", 127));
		var walk = fake(MenuEntry.class, Map.of("getOption", "Walk here", "getTarget", ""));
		var atk = fake(MenuEntry.class, Map.of("getOption", "Attack", "getTarget", "<col=ffff00>Great Olm<col=ff00>  (level-1043)"));
		var menu = new MenuEntry[]{fake(MenuEntry.class, Map.of("getOption", "Cancel", "getTarget", "")), walk, atk};
		var c = new HashMap<String, Object>();
		c.put("getLocalPlayer", me.proxy);
		c.put("getTopLevelWorldView", wv);
		c.put("getGameCycle", (Supplier<Object>) () -> gc);
		c.put("getWidgetRoots", (Supplier<Object>) () -> roots);
		c.put("getWidget", (Fn) a -> a.length == 1 && Integer.valueOf(net.runelite.api.gameval.InterfaceID.Chatbox.SCROLLAREA).equals(a[0]) ? chatArea : null);
		c.put("getModIcons", (Supplier<Object>) () -> modIcons);
		c.put("getCanvasWidth", 1280);
		c.put("getCanvasHeight", 720);
		c.put("getViewportWidth", 1280);
		c.put("getViewportHeight", 720);
		c.put("getMinimapZoom", 4.0);
		c.put("getRevision", 233);
		c.put("getVarbitValue", (Fn) a -> 0);
		c.put("getVarpValue", (Fn) a -> 0);
		c.put("getVarcIntValue", (Fn) a -> 0);
		c.put("getItemContainer", (Fn) a -> containers.get(a[0]));
		c.put("getEnergy", 10000);
		c.put("getPreferences", prefs);
		c.put("getMusicVolume", 0);
		c.put("getSkillExperiences", xp);
		c.put("getBoostedSkillLevels", boosted);
		c.put("getRealSkillLevels", real);
		c.put("getCameraYaw", (Supplier<Object>) () -> camYaw);
		c.put("getCameraPitch", 383);
		c.put("getScale", 512);
		c.put("getCameraX", (Supplier<Object>) () -> me.lx);
		c.put("getCameraY", (Supplier<Object>) () -> me.ly);
		c.put("getCameraZ", -1200);
		c.put("getMouseCanvasPosition", (Supplier<Object>) () -> new Point(mouseX, mouseY));
		c.put("getMenuEntries", menu);
		c.put("getMouseCurrentButton", (Supplier<Object>) () -> button);
		client = fake(Client.class, c);
		cm = config(configKeys);
		ib = infoBoxes(8);
		for (int i = 0; i < 200; i++) spawnLoc(null, i < 6);
	}

	void addPlayer() {
		var a = new A(false, nextIdx++ % 2000, me.x + r.nextInt(21) - 10, me.y + r.nextInt(21) - 10);
		players.add(a);
		playerList.add(a.proxy);
	}

	void addNpc() {
		var a = new A(true, nextIdx++ % 32000, me.x + r.nextInt(17) - 8, me.y + r.nextInt(17) - 8);
		npcs.add(a);
		npcList.add(a.proxy);
	}

	/** An object after the map loaded: [some of them animate, as Olm's head and hands do]. */
	void spawnLoc(Object t, boolean animates) {
		int x = me.x + r.nextInt(41) - 20, y = me.y + r.nextInt(41) - 20, id = 29000 + r.nextInt(900);
		int[] anim = {-1, 0};
		var rend = animates ? fake(DynamicObject.class, Map.of("getAnimFrame", (Supplier<Object>) () -> anim[1],
			"getAnimation", (Supplier<Object>) () -> anim[0] < 0 ? null : fake(Animation.class, Map.of("getId", anim[0])))) : null;
		var m = new HashMap<String, Object>(Map.of("getId", id, "getWorldLocation", new WorldPoint(x, y, 0), "getConfig", 10));
		if (rend != null) { m.put("getRenderable", rend); dyn.add(anim); }
		var o = fake(GameObject.class, m);
		locs.add(o);
		if (t != null) on(t, "loc", o, 10);
	}

	/** Interfaces open: groups roots of w parts each (layers holding sprites, text, items and boxes), all drawn. */
	static Widget[] tree(int groups, int w) {
		var roots = new Widget[groups];
		for (int g = 0; g < groups; g++) roots[g] = group(100 + g, w);
		return roots;
	}

	static Widget group(int gid, int w) {
		var kids = new Widget[w];
		for (int i = 0; i < w; i++) kids[i] = widget(gid << 16 | i + 1, i % 4 == 0 ? 4 : i % 4 == 1 ? 5 : i % 4 == 2 ? 3 : 5, 10 + i * 3 % 500, 10 + gid * 15 % 600, i % 7 == 0 ? 995 : -1, null);
		return widget(gid << 16, 0, 0, 0, -1, kids);
	}

	static Widget widget(int id, int type, int x, int y, int item, Widget[] kids) {
		var m = new HashMap<String, Object>();
		m.put("getId", id);
		m.put("getType", type);
		m.put("getCanvasLocation", (Supplier<Object>) () -> new Point(x, y));
		m.put("getWidth", type == 0 ? 765 : 36);
		m.put("getHeight", type == 0 ? 503 : 32);
		m.put("getText", type == 4 && id == (100 << 16 | 5) ? (Supplier<Object>) () -> "Time " + clock : type == 4 ? "Party member " + (id & 0xffff) : "");
		m.put("getSpriteId", type == 5 ? 1000 + (id & 0xff) : -1);
		m.put("getItemId", item);
		m.put("getItemQuantity", 1);
		m.put("getIndex", -1);
		m.put("getTextColor", 0xff981f);
		m.put("getFontId", 495);
		if (kids != null) m.put("getStaticChildren", kids);
		return fake(Widget.class, m);
	}

	static Object unsafeNew(Class<?> c) throws Exception {
		var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
		f.setAccessible(true);
		var u = f.get(null);
		return u.getClass().getMethod("allocateInstance", Class.class).invoke(u, c);
	}

	static void set(Object o, Class<?> c, String field, Object v) throws Exception {
		var f = c.getDeclaredField(field);
		f.setAccessible(true);
		f.set(o, v);
	}

	/** RuneLite's own ConfigManager over n keys: the overlay plugins that are on by default, the GPU plugin, and the rest a profile carries. */
	ConfigManager config(int n) throws Exception {
		var cm = (ConfigManager) unsafeNew(ConfigManager.class);
		var cd = Class.forName("net.runelite.client.config.ConfigData");
		var ctor = cd.getDeclaredConstructor(java.io.File.class);
		ctor.setAccessible(true);
		var data = ctor.newInstance(new java.io.File(System.getProperty("java.io.tmpdir"), "anvil-rig-none.properties"));
		var f = cd.getDeclaredField("properties");
		f.setAccessible(true);
		var p = (ConcurrentHashMap<String, String>) f.get(data);
		p.put("runelite.gpuplugin", "true");
		for (var k : "drawDistance smoothBanding expandedMapLoadingChunks fogDepth uiScalingMode colorBlindMode brightTextures unlockFps vsyncMode fpsTarget antiAliasingMode anisotropicFilteringLevel".split(" ")) p.put("gpu." + k, "1");
		for (int i = 0; i < 40; i++) p.put("groundMarker.region_" + (12000 + i * 7), "[{\"regionId\":12889,\"regionX\":" + i + ",\"regionY\":10,\"z\":0,\"color\":\"#FFFF0000\"}]");
		for (int i = 0; i < 10; i++) p.put("npcindicators.k" + i, "v" + i);
		for (int i = 0; p.size() < n; i++) p.put("plugin" + i % 300 + ".key" + i, "value" + i);
		set(cm, ConfigManager.class, "configProfile", data);
		set(cm, ConfigManager.class, "rsProfileConfigProfile", data);
		return cm;
	}

	InfoBoxManager infoBoxes(int n) throws Exception {
		var ib = (InfoBoxManager) unsafeNew(InfoBoxManager.class);
		var ov = (InfoBoxOverlay) unsafeNew(InfoBoxOverlay.class);
		var list = new ArrayList<InfoBox>();
		for (int i = 0; i < n; i++) {
			var img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
			for (int k = 0; k < 32; k++) img.setRGB(k, i, 0xff00ff00 + k);
			int j = i;
			list.add(new InfoBox(img, null) {
				@Override public String getText() { return "" + j; }
				@Override public Color getTextColor() { return Color.WHITE; }
			});
		}
		set(ov, InfoBoxOverlay.class, "infoBoxes", list);
		set(ib, InfoBoxManager.class, "layers", new LinkedHashMap<>(Map.of("InfoBoxOverlay", ov)));
		return ib;
	}

	/** What one game tick brings: everyone moves, the hits and new projectiles of the fight, a few sounds and graphics, a chat line or two. */
	void events(Object t, int hits, int newShots) {
		gc += 30;
		for (var a : players) a.tick();
		for (var a : npcs) a.tick();
		for (var d : dyn) if (r.nextInt(20) == 0) { d[0] = d[0] < 0 ? 7345 : -1; d[1] = 0; }
		var all = new ArrayList<A>(players);
		all.addAll(npcs);
		for (int i = 0; i < hits; i++) {
			var a = all.get(r.nextInt(all.size()));
			int amt = r.nextInt(50), end = gc + 60;
			on(t, "hit", a.proxy, fake(Hitsplat.class, Map.of("getAmount", amt, "getHitsplatType", 16, "getDisappearsOnGameCycle", end)), me.proxy, gc);
		}
		// Projectiles land after 2 to 4 ticks; until then RuneLite fires ProjectileMoved for each on every client cycle.
		for (int i = shots.size(); i-- > 0; ) if (shotEnd.get(i) < gc) { shots.remove(i); shotEnd.remove(i); }
		for (int i = 0; i < newShots; i++) {
			var from = all.get(r.nextInt(all.size()));
			var to = npcs.isEmpty() ? me : npcs.get(r.nextInt(npcs.size()));
			int end = gc + 60 + r.nextInt(60);
			shots.add(fake(Projectile.class, Map.of("getId", 1340 + r.nextInt(20), "getSourceActor", from.proxy, "getTargetActor", to.proxy,
				"getSourcePoint", new WorldPoint(from.x, from.y, 0), "getTargetPoint", new WorldPoint(to.x, to.y, 0),
				"getStartCycle", gc, "getEndCycle", end, "getSlope", 16, "getStartHeight", 40, "getEndHeight", 36)));
			shotEnd.add(end);
		}
		for (int i = 0; i < 6; i++) on(t, "snd", 2500 + r.nextInt(200), 0, -1, -1, 0);
		for (int i = 0; i < 4; i++) {
			var l = new LocalPoint(me.lx + r.nextInt(1024), me.ly, 0);
			on(t, "gfx", fake(GraphicsObject.class, Map.of("getId", 1350 + i, "getLocation", l, "getZ", 0, "getStartCycle", gc)), client);
		}
		if (r.nextInt(2) == 0) on(t, "chat", ChatMessageType.PUBLICCHAT, players.get(r.nextInt(players.size())).name, "gl on purple " + r.nextInt(1000));
		if (r.nextInt(3) == 0) on(t, "click", true, 400 + r.nextInt(100), 300, now);
		xp[r.nextInt(xp.length)] += 120;
	}

	/** A client frame: actors drawn a step on; when moving, the camera turns and the mouse moves. */
	void frameState(boolean moving) {
		for (var a : players) a.frame();
		for (var a : npcs) a.frame();
		if (++frames % 5 == 0) clock++;
		if (moving) { camYaw = (camYaw + 3) & 2047; mouseX = 200 + (mouseX + 7) % 800; mouseY = 100 + (mouseY + 3) % 400; }
	}

	/** Churn: k players leave and k others come (new index, new look); likewise NPCs. */
	void churn(int k, int kn) {
		for (int i = 0; i < k && players.size() > 1; i++) { players.remove(1 + r.nextInt(players.size() - 1)); addPlayer(); }
		for (int i = 0; i < kn && !npcs.isEmpty(); i++) { npcs.remove(r.nextInt(npcs.size())); addNpc(); }
		sync();
	}

	/** Rebuilds the actor lists from players and npcs (after churn, so the client's lists and ours agree). */
	void sync() {
		playerList.clear();
		for (var a : players) playerList.add(a.proxy);
		npcList.clear();
		for (var a : npcs) npcList.add(a.proxy);
	}

	/** ns for one proxy call (to take out of a timing: the real client's getter is a field read). */
	static double proxyNs() {
		var m = new HashMap<String, Object>();
		int[] v = {1};
		m.put("getAnimation", (Supplier<Object>) () -> v[0]);
		var a = fake(Actor.class, m);
		long s = 0;
		for (int i = 0; i < 2_000_000; i++) s += a.getAnimation();
		long t = System.nanoTime();
		for (int i = 0; i < 5_000_000; i++) s += a.getAnimation();
		double ns = (System.nanoTime() - t) / 5e6;
		if (s == 42) System.out.print("");
		return ns;
	}
}
