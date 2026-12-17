package com.anvilreel;

import com.google.gson.Gson;
import java.io.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.GZIPOutputStream;
import net.runelite.api.*;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.widgets.Widget;

/**
 * Scene replay: the last minute of play as data, one frame a tick: who stood near us doing what (pose,
 * animation, spot animation, health bar), hitsplats and projectiles. Nothing leaves the client until
 * the site orders a clip (or a session records: AnvilPlugin.rec); then the clip's stretch goes up as gzipped JSON and the site draws it.
 * Other players are kept by their scene index and look (the screen's text, chat included, goes as shown); the nearest 160 within 32 tiles (all the client draws), and when a
 * look changes mid-tape the actor carries an 11th element naming the new look; then its true tile (x<<16|y), animation
 * frame, spot anims [id,height,delay,frame], overheads [skull,prayer] and overhead text, trailing nulls dropped. A
 * frame's 7th element is the game cycle; the HUD adds cam [yaw,pitch,scale,vpW,vpH,camX,camY (world, 1/128 tile),camZ (height, down +)], chat [[type,name,text]], click [[red,x,y]], tabs [spellbook,attackStyle,openTab] and lv [boosted..., real...], it (see tick). Our own HUD rides as an optional 6th
 * element, only on ticks it changed: {inv/eq:[id,qty,..], pray:PRAYER0 bits, orbs:[hp,max,pray,max,run,spec,poison], xp:[skill,gained,..]}, rp (rune pouch: 6 runes, 6 amounts).
 * Hits are [actor, amount, type, cycle shown, cycle gone]; shots [id, from, to, fromX, fromY, toX, toY, cycles, startCycle, endCycle, slope,
 * startHeight, endHeight, startPos]. cv adds the client's brightness x100 (5th) and its game build, getRevision (6th: the site picks the cache to draw with). mus [track (varp 3883), music, sound, area volume, master (varp 3796)];
 * snd [[id, delay, loops (0: RuneLite doesn't say), x, y (world, 1/128 tile; -1 for sounds that aren't area sounds), range]]; sl, the scroll layers
 * shown [widgetId, x, y, w, h, scrollX, scrollY]. Between ticks, in the frame after them (ms after the tick before): af [[ms, [i, x, y, facing, pose,
 * poseFrame, animFrame]..]] for others that moved, turned or changed pose (i: index into the tick before's actors; 64 nearest, 10 samples a tick, dropped from a cut too big to send)
 * (older builds: sc [[ms, [widgetId, scrollX, scrollY]..]] for scroll layers that moved; now wf has them); wf, the interface as it changed on a frame, and ix, the menu,
 * the mouseover text and the item selected or dragged (see frame). An interface's list carries [6, group] where another interface
 * is drawn inside it (between its parts, as the client draws them); a text part's colour carries its opacity in the top byte. rl carries the GPU plugin's settings (gpu.*) while it is on,
 * Mouse Tooltips and Interact Highlight, and RuneLite's own (runelite.*: overlay places, info box and tooltip looks). ib: the info boxes
 * shown, in RuneLite's order (name, text, colour, image; never a tooltip, which shows only on hover); ibi: their images. rf: roofs hidden
 * (varbit 12378) and its override (17775). pi, while Player Indicators is on: of each player drawn, "flags,team,friends chat rank,clan title,name"
 * (flags 1 friend, 2 friends chat, 4 clan; ranks -1 none) and w "wilderness,PvP area" (the plugin's PvP-only settings), sent when it changes.
 */
/** SceneTape as it was before the cost work (65b24fd7): the golden test records the same play through both. */
class SceneTapeRef {
	static int KEEP_MS = 60_000, NEAR = 32, MAX_ACTORS = 160;
	ArrayDeque<Object[]> frames = new ArrayDeque<>();
	Map<String, int[]> looks = new HashMap<>();
	Map<String, String> refs = new HashMap<>();
	int n;
	List<Object[]> hits, shots, chat, clicks;
	Set<Projectile> seen = Collections.newSetFromMap(new WeakHashMap<>());
	Map<String, Object> last = new HashMap<>(), base = new HashMap<>();
	int[] xp, lastMv;
	/** Camera, mouse and us on frames they changed: [2, then each: mask, 0.1 ms after the tick, since the last frame, the masked fields of
	 * [yaw, pitch, scale, camX, camY, camZ, mouseX, mouseY, -, ourX, ourY, facing, pose, frame] less the tick's last (first: less 0)]. */
	List<Integer> mv;
	long tickAt, tn, pn;
	/** Objects that came after the map loaded (fires, opened doors): [id, x, y, plane, config]; ground items: [id, qty, x, y, plane]. */
	Map<Object, int[]> locs = new LinkedHashMap<>(), items = new LinkedHashMap<>();
	/** Of those objects, the animation each last played (-1 none), for la. */
	Map<Object, Integer> anims = new HashMap<>();
	List<int[]> gfx, snd;
	List<Object> af, wf, ix;
	/** The interface as the last walk saw it (tick or frame), and our menu, selected and dragged item as last recorded. */
	Map<String, Object> fl = Map.of();
	Object[] lastIx;
	Map<String, String> ims = new HashMap<>();
	int imb;
	int wk, wAt;
	boolean wch;
	List<Actor> near = L(), nx;
	Map<Object, int[]> seenAt = new HashMap<>();
	int afMs;
	{ fresh(); }

	static <T> List<T> L() { return new ArrayList<>(); }
	Actor self;

	static String key(Actor a, Player me) { return a == null ? null : a == me ? "me" : a instanceof NPC ? "n" + ((NPC) a).getIndex() : "p" + ((Player) a).getId(); }

	/** Client thread, each game tick while clips are on. */
	synchronized void tick(Client c, net.runelite.client.config.ConfigManager cm, net.runelite.client.ui.overlay.infobox.InfoBoxManager ib, long now) {
		var me = c.getLocalPlayer();
		var wv = c.getTopLevelWorldView();
		if (me == null || wv == null) return;
		var at = me.getWorldLocation();
		var acts = new ArrayList<Object[]>();
		nx = L();
		seenAt.clear();
		self = me;
		var all = new ArrayList<Actor>();
		wv.players().forEach(all::add);
		wv.npcs().forEach(all::add);
		all.sort(Comparator.comparingInt(a -> a.getWorldLocation().distanceTo2D(at)));
		int gc = c.getGameCycle();
		for (var a : all) add(acts, a, me, at, wv, gc);
		near = nx;
		var u = fl = ui(c, last);
		// The canvas, the minimap zoom (pixels a tile, x100), and the width it shows at (stretched mode: the cursor is not stretched).
		var tp = c.getTextureProvider();
		u.put("cv", new int[]{c.getCanvasWidth(), c.getCanvasHeight(), (int) Math.round(c.getMinimapZoom() * 100), c.isStretchedEnabled() ? c.getStretchedDimensions().width : c.getCanvasWidth(), tp == null ? 0 : (int) Math.round(tp.getBrightness() * 100), c.getRevision()});
		var d = diff(u);
		// Overlays of the plugins on (the site redraws them): "group.key" -> raw setting, markers of loaded regions only; "sb" x,y,width,id
		// of the status bars' widget. "+": on by default; the on/off key drops ":..:". Then the tiles walked to and under the mouse.
		var rl = new TreeMap<String, String>();
		var rg = new HashSet<String>();
		for (int r : wv.getMapRegions()) rg.add("region_" + r);
		for (var e : "+groundMarker +npcindicators tileindicators objectindicators customcursor inventorytags +itemCharge +runepouch statusbars gpu +opponentinfo +MonsterHP +radiusmarker:s: npc:Un:aggroArea +mousehighlight interacthighlight +regenmeter +prayer +itemstat +runelite +playerindicators".split(" ")) {
			var g = e.replaceAll("[+:]", "");
			if (Boolean.parseBoolean(Objects.toString(cm.getConfiguration("runelite", e.replaceAll("[+]|:.*:", "").toLowerCase() + "plugin"), "" + e.startsWith("+")))) {
				rl.put(g, "on");
				for (var k : cm.getConfigurationKeys(g + ".")) { var s = k.substring(g.length() + 1); if (!s.startsWith("region_") || rg.contains(s)) rl.put(k, cm.getConfiguration(g, s)); }
			}
		}
		if (rl.containsKey("itemCharge")) for (var k : cm.getRSProfileConfigurationKeys("itemCharge", cm.getRSProfileKey(), "")) rl.put("itemCharge." + k, cm.getRSProfileConfiguration("itemCharge", k));
		if (rl.containsKey("statusbars"))
			for (int v : new int[]{10551369, 10747974, 35913808, 983043}) {
				var w = c.getWidget(v);
				if (w != null && !w.isHidden()) { var p = w.getCanvasLocation(); rl.put("sb", p.getX() + "," + p.getY() + "," + w.getWidth() + "," + v); break; }
			}
		// Player Indicators: of each player drawn, name, flags (1 friend, 2 friends chat, 4 clan), team, friends chat rank, clan title; w: wilderness, PvP area.
		if (rl.containsKey("playerindicators")) {
			var pi = new TreeMap<String, String>(Map.of("w", c.getVarbitValue(5963) + "," + c.getVarbitValue(8121)));
			var cc = c.getClanChannel();
			var cs = c.getClanSettings();
			for (var a : nx) if (a instanceof Player) {
				var p = (Player) a;
				var f = c.getFriendsChatManager() == null ? null : c.getFriendsChatManager().findByName(p.getName().replaceAll("<.*?>", ""));
				var m = cs == null || cc == null ? null : cc.findMember(p.getName());
				pi.put(key(p, me), ((p.isFriend() ? 1 : 0) | (p.isFriendsChatMember() ? 2 : 0) | (p.isClanMember() ? 4 : 0)) + "," + p.getTeam() + "," + (f == null ? -1 : f.getRank().getValue()) + "," + (m == null || cs.titleForRank(m.getRank()) == null ? -1 : cs.titleForRank(m.getRank()).getId()) + "," + p.getName());
			}
			d.putAll(diff(Map.of("pi", pi)));
		}
		// The rune pouch's runes then amounts, while its plugin draws them.
		if (rl.containsKey("runepouch")) d.putAll(diff(Map.of("rp", IntStream.of(29, 1622, 1623, 14285, 15373, 15374, 1624, 1625, 1626, 14286, 15375, 15376).map(c::getVarbitValue).toArray())));
		// Info boxes shown (none while the bank PIN is open; at most 30): ib [[name, text, colour (Color.toString), image]]; ibi each image (a hash
		// of its pixels) once, a PNG in base64, up to 200,000 characters of them a session.
		var bs = new ArrayList<Object[]>();
		if (!pin(c)) for (var b : ib.getInfoBoxes()) try {
			var m = b.getImage();
			var h = "" + Arrays.hashCode(m.getRGB(0, 0, m.getWidth(), m.getHeight(), null, 0, m.getWidth()));
			var o = new ByteArrayOutputStream();
			if (!ims.containsKey(h) && imb < 200_000 && javax.imageio.ImageIO.write(m, "png", o)) imb += ims.merge(h, Base64.getEncoder().encodeToString(o.toByteArray()), String::concat).length();
			if (b.render() && bs.size() < 30) bs.add(new Object[]{b.getName(), b.getText(), "" + b.getTextColor(), h});
		} catch (Exception x) {}
		var dl = c.getLocalDestinationLocation();
		var hv = wv.getSelectedSceneTile();
		// In an instance, the map chunks it copies (packed as the client has them, [plane][x * 13 + y]): [baseX, baseY, planes]; 0 outside one.
		d.putAll(diff(Map.of("it", wv.isInstance() ? new Object[]{wv.getBaseX(), wv.getBaseY(), Arrays.stream(wv.getInstanceTemplateChunks()).map(p -> Arrays.stream(p).flatMapToInt(Arrays::stream).toArray()).toArray()} : 0, "rl", rl, "ib", bs, "ibi", new TreeMap<>(ims), "rf", new int[]{c.getVarbitValue(12378), c.getVarbitValue(17775)}, "tl", new int[]{dl == null ? -1 : wv.getBaseX() + dl.getSceneX() << 16 | wv.getBaseY() + dl.getSceneY(), hv == null ? -1 : hv.getWorldLocation().getX() << 16 | hv.getWorldLocation().getY()})));
		// Boosted levels then real ones, in Skill order (3 Hitpoints, 5 Prayer).
		var lv = levels(c);
		int h = lv.length / 2;
		d.putAll(diff(Map.of("cam", new int[]{c.getCameraYaw(), c.getCameraPitch(), c.getScale(), c.getViewportWidth(), c.getViewportHeight(), c.getCameraX() + (wv.getBaseX() << 7), c.getCameraY() + (wv.getBaseY() << 7), c.getCameraZ()},
			"inv", items(c.getItemContainer(93)), "eq", items(c.getItemContainer(94)), "pray", c.getVarpValue(83), "orbs",
			new int[]{lv[3], lv[h + 3], lv[5], lv[h + 5], c.getEnergy() / 100, c.getVarpValue(300) / 10, c.getVarpValue(102)},
			// The other side tabs: spellbook, attack style, open tab; levels (boosted then real) for stats and spells.
			"tabs", new int[]{c.getVarbitValue(4070), c.getVarpValue(43), c.getVarcIntValue(171)}, "lv", lv, "dl", flat(locs.values()), "gi", flat(items.values()),
			"mus", new int[]{c.getVarpValue(3883), c.getMusicVolume(), c.getPreferences().getSoundEffectVolume(), c.getPreferences().getAreaSoundEffectVolume(), c.getVarpValue(3796)})));
		var x = c.getSkillExperiences().clone();
		var g = new ArrayList<Integer>();
		for (int i = 0; xp != null && i < x.length; i++) if (x[i] > xp[i]) Collections.addAll(g, i, x[i] - xp[i]);
		xp = x;
		if (!g.isEmpty()) d.put("xp", g);
		var la = la();
		if (!la.isEmpty()) d.put("la", la);
		// This tick's events, those there were.
		Map.of("gfx", gfx, "chat", chat, "click", clicks, "mv", mv, "af", af, "wf", wf, "ix", ix, "snd", snd).forEach((k, v) -> { if (!v.isEmpty()) d.put(k, v); });
		frames.add(new Object[]{now, at.getPlane(), acts, hits, shots, d.isEmpty() ? null : d, gc});
		fresh();
		tickAt = now;
		tn = System.nanoTime();
		while (now - (long) frames.peekFirst()[0] > KEEP_MS) {
			var o = frames.pollFirst();
			into(base, o);
		}
	}

	/** Of our own HUD state, the parts that differ from the last tick's. */
	/** A frame's state changes into m. */
	static void into(Map m, Object[] f) { if (f.length > 5 && f[5] != null) m.putAll((Map) f[5]); }

	static Object arr(Object o) { return o instanceof List ? ((List<?>) o).toArray() : o; }

	Map<String, Object> diff(Map<String, Object> s) {
		var d = new HashMap<String, Object>();
		s.forEach((k, v) -> { if (!Objects.deepEquals(arr(last.get(k)), arr(v))) d.put(k, v); });
		last.putAll(s);
		return d;
	}

	static int[] items(ItemContainer ic) {
		return ic == null ? new int[0] : Arrays.stream(ic.getItems()).flatMapToInt(i -> IntStream.of(i.getId(), i.getQuantity())).toArray();
	}

	void add(List<Object[]> out, Actor a, Player me, WorldPoint at, WorldView wv, int gc) {
		var w = a.getWorldLocation();
		var lp = a.getLocalLocation();
		if (lp == null || out.size() >= MAX_ACTORS || w.getPlane() != at.getPlane() || w.distanceTo2D(at) > NEAR) return;
		var k = key(a, me);
		var p = a instanceof Player ? (Player) a : null;
		var pc = p == null ? null : p.getPlayerComposition();
		var r = k;
		if (pc != null) {
			var e = pc.getEquipmentIds();
			var l = Arrays.copyOf(e, e.length + 6);
			l[e.length] = pc.getGender();
			System.arraycopy(pc.getColors(), 0, l, e.length + 1, 5);
			r = refs.get(k);
			if (r == null || !Arrays.equals(looks.get(r), l)) {
				if (looks.size() > 3000) { looks.clear(); refs.clear(); }
				looks.put(r = r == null ? k : k + "~" + ++n, l);
				refs.put(k, r);
			}
		}
		var sp = new ArrayList<int[]>();
		for (var g : a.getSpotAnims()) sp.add(new int[]{g.getId(), g.getHeight(), g.getStartCycle() - gc, g.getFrame()});
		var hi = p == null ? null : p.getOverheadIcon();
		var o = new Object[]{k, a instanceof NPC ? ((NPC) a).getId() : -1, (wv.getBaseX() << 7) + lp.getX(), (wv.getBaseY() << 7) + lp.getY(),
			a.getCurrentOrientation(), a.getAnimation(), a.getPoseAnimation(), a.getGraphic(), a.getHealthRatio(), a.getHealthScale(),
			r.equals(k) ? null : r, w.getX() << 16 | w.getY(), a.getAnimationFrame(), sp.isEmpty() ? null : sp,
			p == null || p.getSkullIcon() < 0 && hi == null ? null : new int[]{p.getSkullIcon(), hi == null ? -1 : hi.ordinal()}, a.getOverheadText()};
		int n = o.length;
		while (o[n - 1] == null) n--;
		out.add(Arrays.copyOf(o, n));
		nx.add(a);
		seenAt.put(a, new int[]{0, (int) o[2], (int) o[3], a.getCurrentOrientation(), a.getPoseAnimation()});
	}

	/** A chat line as it showed. */
	synchronized void chat(ChatMessageType t, String name, String text) { chat.add(new Object[]{t.getType(), name, text}); }

	/** Everything the client draws as interface, as it stands: each open interface ("w" + group) and what it shows, where on the canvas. */
	static Map<String, Object> ui(Client c, Map<String, Object> was) {
		var u = new LinkedHashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		var roots = c.getWidgetRoots();
		if (roots != null) for (var w : roots) walk(w, u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		// The order the client draws them in.
		u.put("wo", u.keySet().stream().filter(k -> k.startsWith("w")).map(k -> Integer.parseInt(k.substring(1))).toArray());
		// An interface that closed since: an empty list (once: one closed before stays out, so the walk never carries every interface ever opened). The PIN: only whether it is open.
		was.forEach((k, v) -> { if (k.startsWith("w") && !u.containsKey(k) && !(v instanceof List && ((List<?>) v).isEmpty())) u.put(k, List.of()); });
		u.put("pin", pin(c));
		return u;
	}

	/**
	 * A widget and its children, skipping what is hidden: sprites, text, items and boxes at canvas x, y. The layers above cut
	 * what shows to [t0, b0) rows and [l0, r0) columns: a sprite, text or item they cut carries that clip, one wholly outside is left out.
	 * [px, py]: where the parent puts its children (its place less its scroll); px below 0 when it has none (or is scrolled across).
	 */
	static void walk(Widget w, Map<String, Object> u, int t0, int b0, int l0, int r0, int px, int py) {
		if (w == null || w.isSelfHidden()) return;
		int g = w.getId() >>> 16;
		// The bank PIN (213): never recorded, nor the mouse while it is open (its buttons are shuffled; where we click is the PIN).
		if (g == 213) return;
		var l = (List<Object>) u.computeIfAbsent("w" + g, k -> L());
		var p = w.getCanvasLocation();
		int x = p.getX(), y = p.getY(), t = w.getType(), wd = w.getWidth(), h = w.getHeight();
		// The client gives a part its canvas place as it draws it, so one a script made since the last frame (a spell's tooltip,
		// remade each client cycle while hovered) has none yet: where its parent puts it, as the client is about to draw it.
		if (x == -1 && w.getIndex() >= 0 && px >= 0) { x = px + w.getRelativeX(); y = py + w.getRelativeY(); }
		int[] k = t0 > y || b0 < y + h || l0 > x || r0 < x + wd ? new int[]{t0, b0, l0, r0} : new int[0];
		// Not drawn this frame (a closed side tab), or a mask the client cuts the minimap and compass with.
		if (x == -1 && y == -1) {}
		// What the client draws itself there (the minimap, the compass): where, and what it is.
		else if (w.getContentType() != 0) l.add(new int[]{4, x, y, wd, h, w.getContentType(), w.getSpriteId()});
		else if (t0 >= y + h || b0 <= y || l0 >= x + wd || r0 <= x) {}
		else if (w.getItemId() > 0) l.add(cat(new int[]{2, x, y, w.getItemId(), w.getItemQuantity(), w.getItemQuantityMode()}, k));
		// Sprites carry flags: 1 tiled, 2 mirrored across, 4 upside down. Items, when the client writes their quantity.
		else if (t == 5 && w.getSpriteId() >= 0) l.add(cat(new int[]{0, x, y, wd, h, w.getSpriteId(), w.getOpacity(), (w.getSpriteTiling() ? 1 : 0) | (w.isFlippedHorizontally() ? 2 : 0) | (w.isFlippedVertically() ? 4 : 0)}, k));
		else if (t == 4 && !w.getText().isEmpty()) {
			var o = new ArrayList<Object>(List.of(1, x, y, wd, h, w.getFontId(), w.getTextColor() | w.getOpacity() << 24, w.getXTextAlignment(), w.getYTextAlignment(), w.getTextShadowed() ? 1 : 0, w.getText()));
			for (int v : k) o.add(v);
			l.add(o);
		}
		// A model (chatheads in dialogue); type 5 is a player's, left out.
		else if (t == 6 && w.getModelType() % 5 > 0) l.add(new int[]{5, x, y, wd, h, w.getModelType(), w.getModelId(), w.getAnimationId(), w.getRotationX(), w.getRotationY(), w.getRotationZ(), w.getModelZoom()});
		else if (t == 3) l.add(new int[]{3, x, y, wd, h, w.getTextColor(), w.getOpacity(), w.isFilled() ? 1 : 0});
		boolean c = t == 0 && y != -1;
		var sl = (List<int[]>) u.get("sl");
		if (c && w.getScrollHeight() > h && sl.size() < 16) sl.add(new int[]{w.getId(), x, y, wd, h, w.getScrollX(), w.getScrollY()});
		for (var ks : new Widget[][]{w.getStaticChildren(), w.getDynamicChildren(), w.getNestedChildren()})
			if (ks != null) for (var ch : ks) {
				// Another interface drawn inside this one: [6, its group] where the client draws it, between this one's parts.
				if (ch != null && ch.getId() >>> 16 != g) l.add(new int[]{6, ch.getId() >>> 16});
				walk(ch, u, c ? Math.max(t0, y) : t0, c ? Math.min(b0, y + h) : b0, c ? Math.max(l0, x) : l0, c ? Math.min(r0, x + wd) : r0, x - w.getScrollX(), y - w.getScrollY());
			}
	}

	static boolean pin(Client c) { var w = c.getWidget(213, 0); return w != null && !w.isHidden(); }

	static int[] cat(int[] a, int[] b) { return IntStream.concat(Arrays.stream(a), Arrays.stream(b)).toArray(); }

	static int[] flat(Collection<int[]> l) { return l.stream().flatMapToInt(Arrays::stream).toArray(); }

	/** la: of the objects in dl, those the server animates (Olm's head and claws), when the animation changes: [x, y, plane, anim (-1 none), frame]... */
	List<Integer> la() {
		var la = new ArrayList<Integer>();
		locs.forEach((o, l) -> {
			var r = o instanceof GameObject ? ((GameObject) o).getRenderable() : o instanceof WallObject ? ((WallObject) o).getRenderable1() : null;
			if (!(r instanceof DynamicObject)) return;
			var y = (DynamicObject) r;
			int id = y.getAnimation() == null ? -1 : y.getAnimation().getId();
			var was = anims.put(o, id);
			if (was == null ? id != -1 : was != id) Collections.addAll(la, l[1], l[2], l[3], id, y.getAnimFrame());
		});
		return la;
	}

	/** A map load: the objects come again with it (and are the map's own then). */
	synchronized void loaded() { locs.clear(); items.clear(); anims.clear(); }

	boolean live;

	/** An object (scenery, wall, floor decoration) came while logged in, after the map loaded; config -1: it went. */
	synchronized void loc(TileObject o, int config) {
		var w = o.getWorldLocation();
		if (config < 0) { locs.remove(o); anims.remove(o); }
		else if (live && locs.size() < 500) locs.put(o, new int[]{o.getId(), w.getX(), w.getY(), w.getPlane(), config});
	}

	synchronized void item(TileItem i, WorldPoint w, boolean add) {
		if (!add) items.remove(i);
		else if (items.size() < 500) items.put(i, new int[]{i.getId(), i.getQuantity(), w.getX(), w.getY(), w.getPlane()});
	}

	/** A graphic played on a tile: [id, x, y (world, 1/128 tile), height, cycles until it starts]. */
	synchronized void gfx(GraphicsObject g, Client c) {
		var wv = c.getTopLevelWorldView();
		var l = g.getLocation();
		if (wv != null && gfx.size() < 100) gfx.add(new int[]{g.getId(), (wv.getBaseX() << 7) + l.getX(), (wv.getBaseY() << 7) + l.getY(), g.getZ(), g.getStartCycle() - c.getGameCycle()});
	}

	static int[] levels(Client c) {
		int n = Skill.values().length;
		return cat(Arrays.copyOf(c.getBoostedSkillLevels(), n), Arrays.copyOf(c.getRealSkillLevels(), n));
	}

	/** Our click this tick: red (an action) or yellow (walk), where on the game canvas. */
	synchronized void click(boolean red, int x, int y, long now) { clicks.add(new Object[]{red ? 1 : 0, x, y, (int) (now - tickAt)}); }

	/** Each client frame: the camera and mouse, when they moved, so a replay turns and points as smoothly as the game did. */
	synchronized void frame(Client c, long now) {
		long nt = System.nanoTime(), f = nt - pn;
		pn = nt;
		var wv = c.getTopLevelWorldView();
		var m = c.getMouseCanvasPosition();
		if (wv == null || tickAt == 0) return;
		var pn = pin(c);
		if (pn) m = new Point(-1, -1);
		// And where we were drawn (world, 1/128 tile) and facing: our own movement exactly as the client drew it.
		var me = c.getLocalPlayer();
		var l = me == null ? null : me.getLocalLocation();
		int bx = wv.getBaseX() << 7, by = wv.getBaseY() << 7;
		var s = new int[]{c.getCameraYaw(), c.getCameraPitch(), c.getScale(), c.getCameraX() + bx, c.getCameraY() + by, c.getCameraZ(), m.getX(), m.getY(), (int) (now - tickAt),
			l == null ? -1 : l.getX() + bx, l == null ? -1 : l.getY() + by, me == null ? 0 : me.getCurrentOrientation(), me == null ? -1 : me.getPoseAnimation(), me == null ? -1 : me.getPoseAnimationFrame()};
		others(s[8], bx, by);
		if (lastMv == null || !Arrays.equals(s, 0, 8, lastMv, 0, 8) || !Arrays.equals(s, 9, 14, lastMv, 9, 14)) mv(s, nt - tn, f);
		if (pn) return;
		// The menu (open: its top-left (the site sizes it as the client does, by its text), and each [option, target] top first; else the top one, the mouseover text), the item selected
		// to use and the one dragged ([x, y, item] on the canvas). ix [[ms, [menu or 0, entries, texts, selected or 0, dragged or 0]]] when it changed.
		var e = c.getMenuEntries();
		boolean open = c.isMenuOpen();
		List<String> t = L();
		for (int i = e.length; i-- > 0 && (open || t.isEmpty()); ) Collections.addAll(t, e[i].getOption(), e[i].getTarget());
		var x = new Object[]{open ? new int[]{c.getMenuX(), c.getMenuY()} : 0, e.length, t, at(c.isWidgetSelected() ? c.getSelectedWidget() : null), at(c.isDraggingWidget() ? c.getDraggedWidget() : null), c.getMouseCurrentButton()};
		if (!Arrays.deepEquals(x, lastIx) && ix.size() < 60) ix.add(new Object[]{s[8], lastIx = x});
		// The interface again, as it changed on this frame (the client answers a click, a key or the wheel on the next frame, not the next tick).
		// wf [[ms, {key: what changed}]]:
		// wo whole, sl and an interface "w" + group as [kept from the start, kept from the end, the parts between].
		// Walked only when it could have changed: the mouse (or camera) moved or clicked, or the last walk found a change (it goes on
		// changing: a scroll, the client laying a new part out a frame later); else every 100 ms (the wheel, keys, timers, typing).
		int y = mv.size() << 8 | clicks.size();
		if (!wch && y == wk && s[8] - wAt < 100) return;
		wk = y;
		wAt = s[8];
		var u = ui(c, fl);
		var d = new HashMap<String, Object>();
		u.forEach((k, v) -> {
			var o = fl.getOrDefault(k, List.of());
			if (v instanceof List) {
				List<?> a = (List<?>) o, b = (List<?>) v;
				int p = 0, q = 0, n = a.size(), z = b.size();
				while (p < n && p < z && Objects.deepEquals(a.get(p), b.get(p))) p++;
				while (q < n - p && q < z - p && Objects.deepEquals(a.get(n - 1 - q), b.get(z - 1 - q))) q++;
				if (p < n || p < z) d.put(k, new Object[]{p, q, b.subList(p, z - q)});
			} else if (!Objects.deepEquals(o, v)) d.put(k, v);
		});
		fl = u;
		if (wch = !d.isEmpty() && wf.size() < 30) wf.add(new Object[]{s[8], d});
	}

	static Object at(Widget w) {
		if (w == null) return 0;
		var p = w.getCanvasLocation();
		return new int[]{p.getX(), p.getY(), w.getItemId()};
	}

	/** Each client frame, between ticks: where the others were drawn and the scroll layers that scrolled (see the class comment). */
	void mv(int[] s, long t, long f) {
		var b = mv.isEmpty() && mv.add(2) ? new int[14] : lastMv;
		int i = mv.size(), m = 0;
		Collections.addAll(mv, 0, (int) (t / 100_000), (int) Math.min(f / 100_000, 9999));
		for (int k = 0; k < 14; k++) if (k != 8 && s[k] != b[k]) { m |= 1 << k; mv.add(s[k] - b[k]); }
		mv.set(i, m);
		lastMv = s;
	}

	void others(int ms, int bx, int by) {
		var r = new ArrayList<Object>(List.of(ms));
		for (int i = 0; i < near.size() && i < 64 && af.size() < 10 && ms - afMs >= 50; i++) {
			var a = near.get(i);
			var l = a.getLocalLocation();
			if (l == null || a == self) continue;
			var s = new int[]{i, bx + l.getX(), by + l.getY(), a.getCurrentOrientation(), a.getPoseAnimation(), a.getPoseAnimationFrame(), a.getAnimationFrame()};
			var o = seenAt.put(a, s);
			if (o == null || !Arrays.equals(o, 1, 5, s, 1, 5)) r.add(s);
		}
		if (r.size() > 1) { af.add(r); afMs = ms; }
	}

	synchronized void hit(Actor a, Hitsplat h, Player me, int gc) { hits.add(new Object[]{key(a, me), h.getAmount(), h.getHitsplatType(), gc, h.getDisappearsOnGameCycle()}); }

	/** A sound played: x and y -1 unless it is an area sound. */
	synchronized void snd(int id, int delay, int x, int y, int range) { if (snd.size() < 64) snd.add(new int[]{id, delay, 0, x, y, range}); }

	/** RuneLite reports a projectile on every frame it moves: kept once, where it starts and where it lands. */
	synchronized void shot(Projectile p, Player me) {
		if (!seen.add(p)) return;
		var f = p.getSourcePoint();
		var t = p.getTargetPoint();
		shots.add(new Object[]{p.getId(), key(p.getSourceActor(), me), key(p.getTargetActor(), me), f == null ? 0 : f.getX(), f == null ? 0 : f.getY(),
			t == null ? 0 : t.getX(), t == null ? 0 : t.getY(), p.getEndCycle() - p.getStartCycle(), p.getStartCycle(), p.getEndCycle(), p.getSlope(), p.getStartHeight(), p.getEndHeight(), p.getStartPos()});
	}

	/** A tick's events start again (the lists the last went up in stay with it). */
	void fresh() {
		hits = L(); shots = L(); chat = L(); clicks = L(); mv = L();
		gfx = L(); af = L(); wf = L(); ix = L(); snd = L();
		afMs = -99;
		wAt = 0;
	}

	synchronized void clear() {
		frames.clear(); looks.clear(); refs.clear(); last.clear(); base.clear(); near.clear(); anims.clear(); seenAt.clear();
		// Nothing of the client's held once off: the actors of the last tick go with it.
		self = null;
		nx = null;
		fresh();
		xp = null;
		lastMv = null;
		tickAt = 0;
	}

	/** The frames from {@code from} to {@code to} (epoch ms) and the looks of who is in them, gzipped JSON; null when none.
	 * With {@code full} the first frame carries our whole HUD as it stood then (a live stream's batches only every 30 s). */
	synchronized byte[] cut(long from, long to, Gson gson, boolean full) throws IOException {
		var fs = new ArrayList<Object[]>();
		var lk = new HashMap<String, int[]>();
		var st = new HashMap<>(base);
		for (var f : frames) if ((long) f[0] < from) into(st, f);
		else if ((long) f[0] <= to) {
			if (fs.isEmpty() && full) {
				for (var k : "xp chat click mv gfx af snd wf ix la".split(" ")) st.remove(k);
				into(st, f);
				f = Arrays.copyOf(f, Math.max(6, f.length));
				f[5] = st;
			}
			fs.add(f);
			for (var a : (List<Object[]>) f[2]) { var r = (String) (a.length > 10 && a[10] != null ? a[10] : a[0]); if (looks.containsKey(r)) lk.put(r, looks.get(r)); }
		}
		if (fs.isEmpty()) return null;
		for (int lean = 0; ; lean++) {
			var out = new ByteArrayOutputStream();
			try (var z = new GZIPOutputStream(out)) { z.write(gson.toJson(Map.of("v", 1, "frames", fs, "looks", lk)).getBytes("UTF-8")); }
			// Over what the site takes (a crowd moving): sent again without the others between ticks.
			if (out.size() < 500_000 || lean > 0) return out.toByteArray();
			fs.replaceAll(f -> { if (!(f.length > 5 && f[5] instanceof Map)) return f; var m = new HashMap<>((Map<String, Object>) f[5]); m.keySet().removeAll(List.of("af", "wf")); f = f.clone(); f[5] = m; return f; });
		}
	}
}
