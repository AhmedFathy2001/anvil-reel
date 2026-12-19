package com.anvilreel;

import com.google.gson.Gson;
import java.io.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.GZIPOutputStream;
import net.runelite.api.*;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;

/**
 * Scene replay: the last minute of play as data, one frame a tick: who stood near us doing what (pose,
 * animation, spot animation, health bar), hitsplats and projectiles. Nothing leaves the client until
 * the site orders a clip (or a session records: AnvilPlugin.rec); then the clip's stretch goes up as gzipped JSON and the site draws it.
 * Other players are kept by their scene index and look (the screen's text, chat included, goes as shown); the nearest 160 within 32 tiles (all the client draws), and when a
 * look changes mid-tape the actor carries an 11th element naming the new look; then its true tile (x<<16|y), animation
 * frame, spot anims [id,height,delay,frame], overheads [skull,prayer], overhead text and whom it interacts with (its key), trailing nulls dropped. A
 * frame's 7th element is the game cycle; the HUD adds cam [yaw,pitch,scale,vpW,vpH,camX,camY (world, 1/128 tile),camZ (height, down +)], chat [[type,name,text]], click [[red,x,y]], tabs [spellbook,attackStyle,openTab] and lv [boosted..., real...], it (see tick). Our own HUD rides as an optional 6th
 * element, only on ticks it changed: {inv/eq:[id,qty,..], pray:PRAYER0 bits, orbs:[hp,max,pray,max,run,spec,poison], xp:[skill,gained,..]}, rp (rune pouch: 6 runes, 6 amounts).
 * ic/ec: of the inventory and equipment slots whose item names a number (doses, charges: "(3)"), [slot, number]..; the charges
 * the Item Charges plugin keeps itself ride in rl. gip: [id, price].. of each item id first seen this recording (inventory,
 * equipment, ground; a cut's first frame has them all). tk: the game tick, while ground items are listed.
 * dr: objects the map loaded that went since it loaded, [id, x, y, plane, config]..; sc: the scene's [baseX, baseY, sizeX, sizeY].
 * Hits are [actor, amount, type, cycle shown, cycle gone]; shots [id, from, to, fromX, fromY, toX, toY, cycles, startCycle, endCycle, slope,
 * startHeight, endHeight, startPos]. cv adds the client's brightness x100 (5th) and its game build, getRevision (6th: the site picks the cache to draw with). mus [track (varp 3883), music, sound, area volume, master (varp 3796)];
 * snd [[id, delay, loops (0: RuneLite doesn't say), x, y (world, 1/128 tile; -1 for sounds that aren't area sounds), range, muted (1: a plugin muted it, RuneLite's Music mutes; left off when heard)]]; sl, the scroll layers
 * shown [widgetId, x, y, w, h, scrollX, scrollY]. Between ticks, in the frame after them (ms after the tick before): af [[ms, [i, x, y, facing, pose,
 * poseFrame, animFrame]..]] for others that moved, turned or changed pose (i: index into the tick before's actors; 64 nearest, 10 samples a tick, dropped from a cut too big to send)
 * (older builds: sc [[ms, [widgetId, scrollX, scrollY]..]] for scroll layers that moved; now wf has them); wf, the interface as it changed on a frame, and ix, the menu,
 * the mouseover text and the item selected or dragged (see frame). An interface's list carries [6, group] where another interface
 * is drawn inside it (between its parts, as the client draws them); a text part's colour carries its opacity in the top byte. rl carries the GPU plugin's settings (gpu.*) while it is on,
 * Mouse Tooltips and Interact Highlight, and RuneLite's own (runelite.*: overlay places, info box and tooltip looks). ib: the info boxes
 * shown, in RuneLite's order (name, text, colour, image; never a tooltip, which shows only on hover); ibi: their images. wsi: the interface
 * sprites of RuneLite's own (ids below -1, plugins' sprite overrides: Nexus Map, Teleport Maps) shown, "id" -> {"$img": hash}. rf: roofs hidden
 * (varbit 12378) and its override (17775). pi, while Player Indicators is on: of each player drawn, "flags,team,friends chat rank,clan title,name"
 * (flags 1 friend, 2 friends chat, 4 clan; ranks -1 none) and w "wilderness,PvP area" (the plugin's PvP-only settings), sent when it changes.
 * brb: 1 on a tick hidden by the streamer (Be right back: nothing else goes), 0 on the others. World Hider on: no world number
 * pz: on a live stream's pause tick (logged out 1, hopping worlds 2: see pause), always with brb 1, so a site that doesn't know pz
 * shows Be right back. A tick's own flag: never carried into a key frame's whole HUD.
 * goes (the world switcher, "World 302"/"W302" text); private messages never go.
 * ph: [[key, npc id, phase]..] on a tick a boss (PHASES) shows a phase other than its last; grp [party, instance]: hashes (16 hex,
 * "" none) of the party's random nonce (never its id or passphrase, which a short word makes guessable) and of the instance's
 * region (left out with World Hider on), so co-streamers can be matched without either raw value.
 * ov: the overlays RuneLite draws ("plugin/overlay" names only, see overlays), sent when the list changes.
 * gsn, pan, ad, agq: game state steps, animation 11700's loads, NPC deaths and Agility's shortcut gates (see gsn).
 * A key frame (a cut's first, full) carries the whole HUD: eq, pi, grp and ov always, never only on change.
 * The tape container is versioned (TapeWriter.V): every field here is optional to the site, so new ones are added, never changed.
 */
class SceneTape {
	static int KEEP_MS = 60_000, NEAR = 32, MAX_ACTORS = 160;
	ArrayDeque<Object[]> frames = new ArrayDeque<>();
	Map<String, int[]> looks = new java.util.concurrent.ConcurrentHashMap<>();
	Map<String, String> refs = new HashMap<>();
	int n;
	List<Object[]> hits, shots, chat, clicks, cp;
	Set<Projectile> seen = Collections.newSetFromMap(new WeakHashMap<>());
	Map<String, Object> last = new HashMap<>(), base = new HashMap<>();
	int[] xp, lastMv;
	/** Camera, mouse and us on frames they changed: [2, then each: mask, 0.1 ms after the tick, since the last frame, the masked fields of
	 * [yaw, pitch, scale, camX, camY, camZ, mouseX, mouseY, -, ourX, ourY, facing, pose, frame] less the tick's last (first: less 0)]. */
	List<Integer> mv;
	long tickAt, tn, pn;
	/** Objects that came after the map loaded (fires, opened doors): [id, x, y, plane, config]; ground items: [id, qty, x, y, plane,
	 *  despawn tick, visible-to-all tick (game ticks, as tk counts; -1 none), private (1), ownership (TileItem.OWNERSHIP_*)]. */
	Map<Object, int[]> locs = new LinkedHashMap<>(), items = new LinkedHashMap<>();
	/** An item's price (ItemManager), set by the plugin; the ids priced this recording; each item id's number in its name (-1 none). */
	java.util.function.IntToLongFunction price;
	Set<Integer> priced = new HashSet<>();
	Map<Integer, Integer> nums = new HashMap<>();
	/** vb: the vars the scene's multilocs follow (varbit id, or ~varp id) and the house's building mode (2176), [key, value]... when one changes. */
	Set<Integer> vars = new TreeSet<>(BASE_VARS);
	/** Of those objects, the animation each last played (-1 none), for la. */
	Map<Object, Integer> anims = new HashMap<>();
	List<int[]> gfx, snd;
	List<Object> af, wf, ix;
	/** The interface as the last walk saw it (tick or frame), and our menu, selected and dragged item as last recorded. */
	Map<String, Object> fl = Map.of();
	Object[] lastIx;
	/** Info box PNGs by their hash, and the settings' JSON by its hash: sent once each, when the site asks (tape v2). */
	Map<String, byte[]> ims = new HashMap<>();
	/** The rl read last (read again only on a settings change or a map load) and its reference. */
	Map<String, String> rlFor, rlIs;
	final Map<String, byte[]> rlJson = new LinkedHashMap<>();

	/** rl by reference: {"$rl": sha256 of its exact JSON}, that JSON kept to send if asked. */
	Map<String, String> rlRef(Map<String, String> rl) {
		// The status bars' place makes a new map every tick: hashed again only when what it holds changed.
		if (rl != rlFor && !rl.equals(rlFor)) {
			var b = TapeWriter.json(new TreeMap<>(rl));
			var h = TapeWriter.sha256(b);
			rlJson.put(h, b);
			while (rlJson.size() > 4) rlJson.remove(rlJson.keySet().iterator().next());
			rlFor = rl;
			rlIs = Map.of("$rl", h);
		}
		return rlIs;
	}

	/** Copies of the info box PNGs and settings JSON held, by hash (what a chunk saved on this PC may name). */
	synchronized List<Map<String, byte[]>> assets() { return List.of(new HashMap<>(ims), new HashMap<>(rlJson)); }

	/** What the site asked for: a PNG or settings JSON by hash, null when no longer held. */
	synchronized byte[] asset(String kind, String hash) { return "img".equals(kind) ? ims.get(hash) : rlJson.get(hash); }
	int imb;
	int wk;
	long wAt;
	/** wch: the last walk found a change; walked: a frame walked since the tick (which takes that walk). */
	boolean wch, walked;
	/** rl as last read (null: read again). */
	volatile Map<String, String> rlc;
	/** Each info box image's hash, kept while the image is. */
	Map<Object, String> ih = new WeakHashMap<>();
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
		// Over 3,000 looks: only those the tape still shows are kept (an actor whose ref went takes a new one).
		if (looks.size() > 3000) { var keep = new HashSet<>(); for (var f : frames) for (var x : (List<Object[]>) f[2]) keep.add(ref(x)); looks.keySet().retainAll(keep); }
		nx = L();
		seenAt.clear();
		self = me;
		var all = new ArrayList<Actor>();
		wv.players().forEach(all::add);
		wv.npcs().forEach(all::add);
		var dd = new HashMap<Actor, Integer>();
		for (var a : all) dd.put(a, a.getWorldLocation().distanceTo2D(at));
		all.sort(Comparator.comparingInt(dd::get));
		int gc = c.getGameCycle();
		for (var a : all) add(acts, a, me, at, wv, gc);
		near = nx;
		// The interface as the frame last walked it (at most 100 ms ago), else walked now.
		var u = walked ? fl : (fl = ui(c, last));
		walked = false;
		// The canvas, the minimap zoom (pixels a tile, x100), and the width it shows at (stretched mode: the cursor is not stretched).
		var tp = c.getTextureProvider();
		u.put("cv", new int[]{c.getCanvasWidth(), c.getCanvasHeight(), (int) Math.round(c.getMinimapZoom() * 100), c.isStretchedEnabled() ? c.getStretchedDimensions().width : c.getCanvasWidth(), tp == null ? 0 : (int) Math.round(tp.getBrightness() * 100), c.getRevision()});
		var d = diff(u);
		// Overlays of the plugins on (the site redraws them): "group.key" -> raw setting, markers of loaded regions only; "sb" x,y,width,id
		// of the status bars' widget. "+": on by default; the on/off key drops ":..:". Then the tiles walked to and under the mouse.
		// Read again only when a setting changes (ConfigChanged) or a map loads (the regions, the RS profile).
		var rl = rlc;
		if (rl == null) {
			rlc = rl = new TreeMap<>();
			var rg = new HashSet<String>();
			for (int r : wv.getMapRegions()) rg.add("region_" + r);
			rl.putAll(groups(cm::getConfiguration, cm::getConfigurationKeys, rg));
			ichNow = rl.containsKey("tictac7x-charges") ? charges(cm::getConfiguration, cm::getConfigurationKeys) : Map.of();
			// World Hider on (installed): no world number goes, anywhere.
			hw = hiderOn((gr, k) -> cm.getConfiguration(gr, k));
			hideRows = hw && "true".equals(cm.getConfiguration("worldhider", "hideList"));
			// Of RuneLite's own settings only what the site draws (fonts, info boxes, tooltips, overlay places, the drawn hub
			// plugins' switches), and of the installed hub plugins only those it draws: never the whole plugin list.
			var ext = new StringJoiner(",");
			for (var h : DRAWN_HUB) if (("," + cm.getConfiguration("runelite", "externalPlugins") + ",").replace(" ", "").contains("," + h + ",")) ext.add(h);
			rl.keySet().removeIf(k -> k.startsWith("runelite.") && !RUNELITE_KEYS.matcher(k.substring(9)).matches());
			if (ext.length() > 0) rl.put("runelite.externalPlugins", ext.toString());
			// Item Charges' counts kept per account (the RS profile), those the site draws only.
			if (rl.containsKey("itemCharge")) for (var k : cm.getRSProfileConfigurationKeys("itemCharge", cm.getRSProfileKey(), "")) if (KEYS.get("itemCharge").matcher(k).matches()) rl.put("itemCharge." + k, cm.getRSProfileConfiguration("itemCharge", k));
		}
		if (rl.containsKey("statusbars"))
			for (int v : new int[]{10551369, 10747974, 35913808, 983043}) {
				var w = c.getWidget(v);
				if (w != null && !w.isHidden()) { var p = w.getCanvasLocation(); (rl = new TreeMap<>(rl)).put("sb", p.getX() + "," + p.getY() + "," + w.getWidth() + "," + v); break; }
			}
		// Player Indicators: of each player drawn, name, flags (1 friend, 2 friends chat, 4 clan), team, friends chat rank, clan title; w: wilderness, PvP area.
		if (rl.containsKey("playerindicators")) {
			var pi = new TreeMap<String, String>(Map.of("w", c.getVarbitValue(5963) + "," + c.getVarbitValue(8121)));
			var cc = c.getClanChannel();
			var cs = c.getClanSettings();
			for (var a : nx) if (a instanceof Player) {
				var p = (Player) a;
				var f = c.getFriendsChatManager() == null ? null : c.getFriendsChatManager().findByName(net.runelite.client.util.Text.removeTags(p.getName()));
				var m = cs == null || cc == null ? null : cc.findMember(p.getName());
				pi.put(key(p, me), ((p.isFriend() ? 1 : 0) | (p.isFriendsChatMember() ? 2 : 0) | (p.isClanMember() ? 4 : 0)) + "," + p.getTeam() + "," + (f == null ? -1 : f.getRank().getValue()) + "," + (m == null || cs.titleForRank(m.getRank()) == null ? -1 : cs.titleForRank(m.getRank()).getId()) + "," + p.getName());
			}
			d.putAll(diff(Map.of("pi", pi)));
		}
		// The Player-owned House plugin's minimap icons (PohOverlay), when they change.
		var ph = pohIcons(rl, wv, me);
		if (!ph.isEmpty() || last.containsKey("poh")) d.putAll(diff(Map.of("poh", ph)));
		// Entity Hider: its verdicts as its rules (EntityHiderPlugin.shouldDraw) give them here, never the friend, clan,
		// party or ignore facts behind them. ehv [me, other players, NPCs (each 1 model hidden, 2 its 2D hidden),
		// 1 projectiles hidden | 2 dead NPCs hidden, {key: verdict} of the actors drawn whose verdict isn't their kind's];
		// 0 once it's off. Only on change.
		if (rl.containsKey("entityhider")) {
			// Ignore list looked up only while it can change a verdict (Hide ignores unlike Hide others).
			boolean ign = ehOn(rl, "hideIgnores", false) != ehOn(rl, "hidePlayers", true) || ehOn(rl, "hideIgnores", false) != ehOn(rl, "hidePlayers2D", true);
			var ps = party;
			var ic = c.getIgnoreContainer();
			var fol = c.getFollower();
			var dy = dying;
			int meV = ehVerdict(rl, false, true, -1, false, 0), pV = ehVerdict(rl, false, false, -1, false, 0), nV = ehVerdict(rl, true, false, -1, false, 0);
			var ex = new TreeMap<String, Integer>();
			for (var a : nx) {
				int f = hiderFacts(a, me, fol, dy == null ? x -> false : dy, nm -> ps != null && ps.isInParty() && ps.getMemberByDisplayName(nm) != null, nm -> ign && ic != null && ic.findByName(nm) != null);
				boolean npc = a instanceof NPC;
				int v = ehVerdict(rl, npc, a == me, npc ? ((NPC) a).getId() : -1, a.getInteracting() == me, f);
				if (v != (a == me ? meV : npc ? nV : pV)) ex.put(key(a, me), v);
			}
			d.putAll(diff(Map.of("ehv", List.of(meV, pV, nV, (ehOn(rl, "hideProjectiles", false) ? 1 : 0) | (ehOn(rl, "hideDeadNpcs", false) ? 2 : 0), ex))));
		} else if (last.get("ehv") != null && !Integer.valueOf(0).equals(last.get("ehv"))) d.putAll(diff(Map.of("ehv", 0)));
		// FPS Control's number in the corner, while it draws it.
		if (rl.containsKey("fpscontrol") && !"false".equals(rl.get("fpscontrol.drawFps"))) d.putAll(diff(Map.of("fps", c.getFPS())));
		// The rune pouch's runes then amounts, while its plugin draws them.
		if (rl.containsKey("runepouch")) d.putAll(diff(Map.of("rp", IntStream.of(29, 1622, 1623, 14285, 15373, 15374, 1624, 1625, 1626, 14286, 15375, 15376).map(c::getVarbitValue).toArray())));
		// Info boxes shown (none while the bank PIN is open; at most 30): ib [[name, text, colour (Color.toString), image]]; ibi each image (a hash
		// of its pixels) once, a PNG in base64, up to 200,000 characters of them a session.
		var bs = new ArrayList<Object[]>();
		var ibi = new TreeMap<String, Object>();
		if (!pin(c)) for (var b : ib.getInfoBoxes()) if (b.render()) try {
			var m = b.getImage();
			// By reference (tape v2): the hash the site checks, the PNG kept to send once if the site asks for it.
			// The PNG kept is of exactly the pixels hashed (plain ARGB), so the site's hash of it matches.
			var h = ih.computeIfAbsent(m, k -> {
				int w = m.getWidth(), ht = m.getHeight();
				var px = m.getRGB(0, 0, w, ht, null, 0, w);
				var hash = TapeWriter.imageHash(w, ht, px);
				var o = new ByteArrayOutputStream();
				try {
					var copy = new java.awt.image.BufferedImage(w, ht, java.awt.image.BufferedImage.TYPE_INT_ARGB);
					copy.setRGB(0, 0, w, ht, px, 0, w);
					if (!ims.containsKey(hash) && imb < 200_000 && w <= 64 && ht <= 64 && javax.imageio.ImageIO.write(copy, "png", o) && o.size() <= 16_384) { ims.put(hash, o.toByteArray()); imb += o.size(); }
				} catch (IOException x) {}
				return hash;
			});
			if (bs.size() < 30) bs.add(new Object[]{b.getName(), hide(b.getText()), "" + b.getTextColor(), h});
			ibi.put(h, Map.of("$img", h));
		} catch (Exception x) {}
		// wsi: the interface sprites RuneLite itself holds (ids below -1: a plugin's SpriteManager overrides, as Nexus Map draws the
		// Portal Nexus world map and Teleport Maps the spirit tree, fairy ring and other maps) that the interface shows now, each
		// "id" -> {"$img": hash of its pixels}, the PNG kept to send once if the site asks (the site holds none of them, so without
		// this a replay draws those interfaces empty). An additive field: a site that doesn't know it draws what it did before.
		// None shown and none before: no field at all (most ticks of most recordings).
		var wsi = pluginSprites(u, c.getSpriteOverrides());
		if (!wsi.isEmpty() || last.get("wsi") != null) d.putAll(diff(Map.of("wsi", wsi)));
		var dl = c.getLocalDestinationLocation();
		var hv = wv.getSelectedSceneTile();
		// In an instance, the map chunks it copies (packed as the client has them, [plane][x * 13 + y]): [baseX, baseY, planes]; 0 outside one.
		d.putAll(diff(Map.of("it", wv.isInstance() ? new Object[]{wv.getBaseX(), wv.getBaseY(), Arrays.stream(wv.getInstanceTemplateChunks()).map(p -> Arrays.stream(p).flatMapToInt(Arrays::stream).toArray()).toArray()} : 0, "rl", rlRef(rl), "brb", 0, "ib", bs, "ibi", ibi, "rf", new int[]{c.getVarbitValue(12378), c.getVarbitValue(17775)}, "tz", java.util.TimeZone.getDefault().getOffset(now) / 60_000, "vb", vars.stream().flatMapToInt(i -> IntStream.of(i, i < 0 ? c.getVarpValue(~i) : c.getVarbitValue(i))).toArray(), "tl", new int[]{dl == null ? -1 : wv.getBaseX() + dl.getSceneX() << 16 | wv.getBaseY() + dl.getSceneY(), hv == null ? -1 : hv.getWorldLocation().getX() << 16 | hv.getWorldLocation().getY()})));
		var inv = items(c.getItemContainer(93));
		var eq = items(c.getItemContainer(94));
		// Boosted levels then real ones, in Skill order (3 Hitpoints, 5 Prayer).
		var lv = levels(c);
		int h = lv.length / 2;
		d.putAll(diff(Map.of("cam", new int[]{c.getCameraYaw(), c.getCameraPitch(), c.getScale(), c.getViewportWidth(), c.getViewportHeight(), c.getCameraX() + (wv.getBaseX() << 7), c.getCameraY() + (wv.getBaseY() << 7), c.getCameraZ()},
			"inv", inv, "eq", eq, "pray", c.getVarpValue(83), "orbs",
			new int[]{lv[3], lv[h + 3], lv[5], lv[h + 5], c.getEnergy() / 100, c.getVarpValue(300) / 10, c.getVarpValue(102)},
			// The other side tabs: spellbook, attack style, open tab; levels (boosted then real) for stats and spells.
			"tabs", new int[]{c.getVarbitValue(4070), c.getVarpValue(43), c.getVarcIntValue(171)}, "lv", lv, "dl", flat(locs.values()), "gi", flat(items.values()),
			"mus", new int[]{c.getVarpValue(3883), c.getMusicVolume(), c.getPreferences().getSoundEffectVolume(), c.getPreferences().getAreaSoundEffectVolume(), c.getVarpValue(3796)})));
		// The scene: its base and size (tiles; an extended scene is bigger than 104).
		d.putAll(diff(Map.of("dr", flat(dr), "sc", new int[]{wv.getBaseX(), wv.getBaseY(), wv.getSizeX(), wv.getSizeY()})));
		d.putAll(diff(Map.of("ic", nums(c, inv), "ec", nums(c, eq))));
		if (!items.isEmpty()) d.put("tk", c.getTickCount());
		var gp = L();
		if (price != null && !brb) for (var ids : List.of(inv, eq, flat(items.values()))) for (int i = 0; i < ids.length; i += ids == inv || ids == eq ? 2 : 9)
			if (ids[i] > 0 && priced.add(ids[i])) { gp.add(ids[i]); gp.add(price.applyAsLong(ids[i])); }
		if (!gp.isEmpty()) d.put("gip", gp);
		// ToB party names; run energy as the game keeps it; the item under the mouse; in a Party with someone else (only that: never their names or stats).
		var gi = nonce != null && party != null && rl.containsKey("party") && party.isInParty() ? "p" + nonce : "";
		gi += "|" + (wv.isInstance() && !hw ? "i" + at.getRegionID() : "");
		if (!gi.equals(grpIn)) grp = grp(grpIn = gi);
		d.putAll(diff(Map.of("grp", grp)));
		if (overlays != null) d.putAll(diff(Map.of("ov", overlays.get())));
		if (!ph.isEmpty()) d.put("ph", ph);
		var mes = c.getMenuEntries();
		d.putAll(diff(Map.of("tp", IntStream.rangeClosed(330, 334).mapToObj(i -> Objects.toString(c.getVarcStrValue(i), "")).toArray(), "re", c.getEnergy(),
			"hi", hovered(mes), "py", inParty(party, rl.containsKey("party")))));
		var x = c.getSkillExperiences().clone();
		// Absolute xp of the skills that changed (all of them on the first frame): [skill, xp]...
		var xs = new ArrayList<Integer>();
		for (int i = 0; i < x.length; i++) if (xa == null || i >= xa.length || x[i] != xa[i]) Collections.addAll(xs, i, x[i]);
		xa = x;
		if (!xs.isEmpty()) d.put("xa", xs);
		var g = new ArrayList<Integer>();
		for (int i = 0; xp != null && i < x.length; i++) if (x[i] > xp[i]) Collections.addAll(g, i, x[i] - xp[i]);
		xp = x;
		// Item Charges Improved's stored charges that changed (all of them on the first tick): [key, charges, ...].
		var ich = new ArrayList<Object>();
		var held = ichNow == null ? Map.<String, Integer>of() : ichNow;
		for (var e : held.entrySet()) if (ichAt == null || !e.getValue().equals(ichAt.get(e.getKey()))) { ich.add(e.getKey()); ich.add(e.getValue()); }
		ichAt = held;
		if (!ich.isEmpty()) d.put("ich", ich);
		// CoX QoL's instance timer: when the last message that starts or stops it came (see coxTimer).
		if (cxtSaid >= 0) { cxt = new long[]{now, cxtSaid}; cxtSaid = -1; }
		if (cxt != null) d.putAll(diff(Map.of("cxt", cxt)));
		// Game state steps and animation 11700's loads (see gsn), sent when they change; the Agility plugin's shortcut gates while it's on.
		d.putAll(diff(Map.of("gsn", gsn.clone(), "pan", pan)));
		if (rl.containsKey("agility")) d.putAll(diff(Map.of("agq", agilityGates(c))));
		if (!ad.isEmpty()) d.put("ad", ad);
		// This tick's events, those there were.
		Map.of("gfx", gfx, "chat", chat, "click", clicks, "mv", mv, "af", af, "wf", wf, "ix", ix, "snd", snd, "xp", g, "la", la()).forEach((k, v) -> { if (!v.isEmpty()) d.put(k, v); });
		drawn(c);
		if (!cp.isEmpty()) d.put("cp", cp);
		if (!ci.isEmpty() | icons(c.getModIcons())) d.putAll(diff(Map.of("ci", new TreeMap<>(ci))));
		// Hidden (Be right back): nothing of this tick goes, and the first tick shown again carries the whole HUD.
		if (brb) last.clear();
		paused = false;
		frames.add(brb ? new Object[]{now, 0, L(), L(), L(), diff(Map.of("brb", 1)), gc} : new Object[]{now, at.getPlane(), acts, hits, shots, d.isEmpty() ? null : d, gc});
		fresh();
		tickAt = now;
		tn = System.nanoTime();
		while (now - (long) frames.peekFirst()[0] > KEEP_MS) into(base, frames.pollFirst());
	}

	/** Of our own HUD state, the parts that differ from the last tick's. */
	/** A frame's state changes into m. */
	/** A frame's state into m; gip adds to the prices before it. */
	static void into(Map m, Object[] f) {
		if (f.length <= 5 || f[5] == null) return;
		var g = m.get("gip");
		var xa0 = m.get("xa");
		var ich0 = m.get("ich");
		m.putAll((Map) f[5]);
		var xa1 = ((Map) f[5]).get("xa");
		if (xa0 != null && xa1 != null) {
			var by = new TreeMap<Integer, Object>();
			for (var l : List.of((List) xa0, (List) xa1)) for (int i = 0; i + 1 < l.size(); i += 2) by.put(((Number) l.get(i)).intValue(), l.get(i + 1));
			var all = new ArrayList<Object>();
			by.forEach((k, v) -> { all.add(k); all.add(v); });
			m.put("xa", all);
		}
		var ich1 = ((Map) f[5]).get("ich");
		if (ich0 != null && ich1 != null) {
			var by = new TreeMap<String, Object>();
			for (var l : List.of((List) ich0, (List) ich1)) for (int i = 0; i + 1 < l.size(); i += 2) by.put(String.valueOf(l.get(i)), l.get(i + 1));
			var all = new ArrayList<Object>();
			by.forEach((k, v) -> { all.add(k); all.add(v); });
			m.put("ich", all);
		}
		var n = ((Map) f[5]).get("gip");
		if (g != null && n != null) {
			var all = new ArrayList<Object>((List) g);
			all.addAll((List) n);
			m.put("gip", all);
		}
	}

	/** The interfaces Item Stats shows its tooltip over: inventory, bank and its inventory, worn equipment and its inventory. */
	static final Set<Integer> ITEM_STAT_GROUPS = Set.of(149, 12, 15, 387, 85);

	/** The item under the mouse, as Item Stats reads it (the top menu entry's), only over those interfaces: -1 else. */
	static int hovered(net.runelite.api.MenuEntry[] mes) {
		if (mes == null || mes.length == 0) return -1;
		var e = mes[mes.length - 1];
		return e.getItemId() > 0 && ITEM_STAT_GROUPS.contains(e.getParam1() >>> 16) ? e.getItemId() : -1;
	}

	/** Of a container's [id, qty].., the slots whose item name ends in a number ("Prayer potion(3)", "Ring of dueling(8)"): [slot, number]... */
	int[] nums(Client c, int[] ids) {
		var out = new ArrayList<Integer>();
		for (int i = 0; i < ids.length; i += 2) {
			int id = ids[i];
			if (id <= 0) continue;
			int n = nums.computeIfAbsent(id, k -> {
				var def = c.getItemDefinition(k);
				var m = java.util.regex.Pattern.compile("\\((\\d{1,5})\\)$").matcher(def == null || def.getName() == null ? "" : def.getName());
				return m.find() ? Integer.parseInt(m.group(1)) : -1;
			});
			if (n >= 0) Collections.addAll(out, i / 2, n);
		}
		return out.stream().mapToInt(Integer::intValue).toArray();
	}

	/** An actor's look: its own key or the ref it changed to. */
	static Object ref(Object[] a) { return a.length > 10 && a[10] != null ? a[10] : a[0]; }

	static Object arr(Object o) { return o instanceof List ? ((List<?>) o).toArray() : o; }

	Map<String, Object> diff(Map<String, Object> s) {
		var d = new HashMap<String, Object>();
		s.forEach((k, v) -> { if (!Objects.deepEquals(arr(last.get(k)), arr(v))) d.put(k, v); });
		last.putAll(s);
		return d;
	}

	static int[] items(ItemContainer ic) { return ic == null ? new int[0] : Arrays.stream(ic.getItems()).flatMapToInt(i -> IntStream.of(i.getId(), i.getQuantity())).toArray(); }

	void add(List<Object[]> out, Actor a, Player me, WorldPoint at, WorldView wv, int gc) {
		var w = a.getWorldLocation();
		var lp = a.getLocalLocation();
		if (lp == null || out.size() >= MAX_ACTORS || w.getPlane() != at.getPlane() || w.distanceTo2D(at) > NEAR) return;
		var k = key(a, me);
		var p = a instanceof Player ? (Player) a : null;
		var q = a instanceof NPC ? PHASES.get(((NPC) a).getId()) : null;
		if (q != null && !q.equals(phases.put(k, q))) ph.add(new Object[]{k, ((NPC) a).getId(), q});
		var pc = p == null ? null : p.getPlayerComposition();
		var r = k;
		if (pc != null) {
			var e = pc.getEquipmentIds();
			var l = Arrays.copyOf(e, e.length + 6);
			l[e.length] = pc.getGender();
			System.arraycopy(pc.getColors(), 0, l, e.length + 1, 5);
			r = refs.get(k);
			if (r == null || !Arrays.equals(looks.get(r), l)) {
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
			p == null || p.getSkullIcon() < 0 && hi == null ? null : new int[]{p.getSkullIcon(), hi == null ? -1 : hi.ordinal()}, hide(a.getOverheadText()), key(a.getInteracting(), me),
			a instanceof NPC ? overrides(((NPC) a).getModelOverrides()) : null};
		int n = o.length;
		while (o[n - 1] == null) n--;
		out.add(Arrays.copyOf(o, n));
		nx.add(a);
		seenAt.put(a, new int[]{0, (int) o[2], (int) o[3], a.getCurrentOrientation(), a.getPoseAnimation()});
	}

	/**
	 * The models the server put on an NPC in place of its config's (Royal Titans: the titan on its block of ice or
	 * lava), additive as the actor's 18th element: [model ids, recolour to or null, retexture to or null, 1 when it
	 * wears the local player's look]; null when it has none.
	 */
	static Object[] overrides(net.runelite.api.NpcOverrides o) {
		if (o == null) return null;
		var m = o.getModelIds();
		var c = o.getColorToReplaceWith();
		var t = o.getTextureToReplaceWith();
		if (m == null && c == null && t == null && !o.useLocalPlayer()) return null;
		return new Object[]{m, c, t, o.useLocalPlayer() ? 1 : 0};
	}

	/** A chat line as it showed. */
	synchronized void chat(ChatMessageType t, String name, String text) { chat(t, name, text, -1); }

	/** A chat message's text as CoX QoL reads it (Text.standardize): whether it starts or stops its instance timer (cxt). */
	synchronized void coxTimer(String text) {
		if (text == null) return;
		var m = net.runelite.client.util.Text.standardize(text);
		if (m.equals("you have been kicked from the channel.") || m.contains("decided to start the raid without you. sorry.") || m.equals("you are no longer eligible to lead the party.") || m.equals("the raid has begun!")) cxtSaid = 0;
		else if (m.equals("inviting party...") || m.equals("your party has entered the dungeons! come and join them now.")) cxtSaid = 1;
	}

	/** id: the message's node id, so Chat Filter's verdict on it ({@link #shown}) can follow. */
	synchronized void chat(ChatMessageType t, String name, String text, int id) { chat(t, name, text, id, null); }

	/**
	 * sender: the channel a friends chat or clan line came in on ("My Clan"), drawn before it as the client draws
	 * "[My Clan]": an additive 5th element (the 4th is left null; the site keeps a carried line's time there).
	 */
	synchronized void chat(ChatMessageType t, String name, String text, int id, String sender) { chat(t, name, text, id, sender, null); }

	/** icon: the sender's clan rank icon ("<img=n>"), put before the name as the chat box draws it (and kept when the name is read again, coloured). */
	synchronized void chat(ChatMessageType t, String name, String text, int id, String sender, String icon) {
		var kind = kind(t);
		// A private message's words come back as RuneLite's notification line ("Name: message", Chat Notifications' notify
		// on private message): kept as private too, so a stream that hides private messages never shows them that way.
		if (t == ChatMessageType.PRIVATECHAT || t == ChatMessageType.MODPRIVATECHAT) pmEcho(name, text);
		else if (t == ChatMessageType.CONSOLE && echoesPm(text)) kind = "private";
		// Private messages only while the person shows them somewhere (live or recordings); never what they're typing.
		if ("private".equals(kind) && !liveKinds.contains("private") && !recKinds.contains("private") || t == ChatMessageType.CONSOLE && text != null && text.startsWith(LiveChat.MARK)) return;
		var ch = sender == null ? "" : tags(sender).replaceAll("<[^>]*>", "").trim();
		if (icon != null && name != null) name = withIcon(icon, name);
		var line = ch.isEmpty() ? new Object[]{t.getType(), name, chatText(text)} : new Object[]{t.getType(), name, chatText(text), null, ch.length() > 40 ? ch.substring(0, 40) : ch};
		if (icon != null) rankIcons.put(line, icon);
		lineKinds.put(line, kind);
		if (id >= 0) { byId.put(id, line); toColour.put(id, line); }
		toDraw.put(line, new int[1]);
		chat.add(line);
	}

	/** The last few private messages received as RuneLite's notification writes them ("Name: message", visible text). */
	final java.util.Deque<String> pmEchoes = new ArrayDeque<>();

	void pmEcho(String name, String text) {
		if (text == null) return;
		pmEchoes.addLast(echoText(Objects.toString(name, "") + ": " + text));
		while (pmEchoes.size() > 8) pmEchoes.pollFirst();
	}

	/** Whether a console line is a recent private message's notification (its visible words the message's, once). */
	boolean echoesPm(String text) {
		return text != null && pmEchoes.remove(echoText(text));
	}

	/** Visible text: tags out, no-break spaces as spaces, trimmed. */
	static String echoText(String s) {
		return s.replaceAll("<[^>]*>", "").replace('\u00a0', ' ').trim();
	}

	/** A recorded line as the chat box draws it once RuneLite has coloured it (ChatMessageManager's colorChatMessage): the first time only; a line Chat Filter removed stays gone. */
	synchronized void coloured(int id, String text) { coloured(id, text, null); }

	/** name: the sender as the chat box draws it then (its rank and account icons, <img=n>, once the plugins have added them). */
	synchronized void coloured(int id, String text, String name) {
		var line = toColour.remove(id);
		if (line != null && line[2] != null && text != null) line[2] = kept((String) line[2], broadcast(line) ? tail((String) line[2], chatText(text)) : chatText(text));
		if (line != null && name != null && !name.isEmpty()) line[1] = rankIcons.containsKey(line) ? withIcon(rankIcons.get(line), name(name)) : name(name);
	}

	/** Clan chat lines' sender rank icons (by identity). */
	final Map<Object[], String> rankIcons = Collections.synchronizedMap(new WeakHashMap<>());

	/** The rank icon before a name, unless the name already has an icon. */
	static String withIcon(String icon, String name) { return name.contains("<img=") ? name : icon + name; }

	/** A sender's name: its icons (<img=n>) and the name, nothing else (no colour, at most 64 characters). */
	static String name(String s) {
		var t = s.replaceAll("<(?!img=\\d{1,4}>)[^>]*>", "").trim();
		return t.length() > 64 ? t.substring(0, 64) : t;
	}

	/** A price as the game writes it in a drop line: "(2,924,002 coins)". */
	static final java.util.regex.Pattern PRICE = java.util.regex.Pattern.compile("\\((\\d{1,3}(?:,\\d{3})*) coins\\)");
	/** The same price slot empty, as the chat box's colouring sees a clan drop broadcast: "( coins)". */
	static final java.util.regex.Pattern NO_PRICE = java.util.regex.Pattern.compile("\\(\\s*coins\\)");

	/**
	 * The line as drawn, with one repair: a clan drop broadcast reaches the chat box's colouring with its value not yet written
	 * in ("( coins)"), so the price the line came with ("(2,924,002 coins)") goes back in that slot, and nothing else. Every
	 * other difference (a censored word, a masked world) is the drawn line's. Only on the colouring, never on Chat Filter's verdict.
	 */
	static String kept(String was, String now) {
		if (was == null || now == null) return now;
		var p = PRICE.matcher(was.replaceAll("<[^>]*>", ""));
		var slot = NO_PRICE.matcher(now);
		if (!p.find() || !slot.find() || NO_PRICE.matcher(now.substring(slot.end())).find()) return now;
		return now.substring(0, slot.start()) + "(" + p.group(1) + " coins)" + now.substring(slot.end());
	}

	/**
	 * A clan broadcast reaches Chat Filter and the colouring with its last words not yet written in ("Fruitytu has completed a
	 * quest: ", the quest's name missing): the words the line came with go back after it. Only when what they saw is the start
	 * of the line, word for word, and stops short (a censored or masked word is never put back); every other difference stays theirs.
	 */
	static String tail(String was, String now) {
		if (was == null || now == null) return now;
		var at = new int[was.length() + 1];
		var vw = vis(was, at);
		var vn = vis(now, null).strip();
		// What they saw may start with an icon and a space the line came without ("<img=2> Fruitytu ...").
		int lead = vw.length() - vw.stripLeading().length();
		if (vn.isEmpty() || vw.length() <= lead + vn.length() || !vw.startsWith(vn, lead) || vw.substring(lead + vn.length()).isBlank()) return now;
		return now.stripTrailing() + was.substring(at[lead + vn.length() - 1] + 1);
	}

	/** Clan broadcasts (the clan's and a guest clan's notices): the lines whose last words come late (tail). */
	static boolean broadcast(Object[] line) { return Integer.valueOf(ChatMessageType.CLAN_MESSAGE.getType()).equals(line[0]) || Integer.valueOf(ChatMessageType.CLAN_GUEST_MESSAGE.getType()).equals(line[0]); }

	/** Chat lines by node id, until the chat box first colours them. */
	final Map<Integer, Object[]> toColour = new LinkedHashMap<Integer, Object[]>() {
		@Override protected boolean removeEldestEntry(Map.Entry<Integer, Object[]> e) { return size() > 200; }
	};

	/** A recorded line as the chat box shows it, once Chat Filter (or any plugin) has run: censored, or removed (gone). The first verdict counts. */
	synchronized void shown(int id, String text, boolean gone) {
		var line = byId.remove(id);
		if (line != null) line[2] = gone ? null : broadcast(line) ? tail((String) line[2], chatText(text)) : chatText(text);
	}

	/** Chat lines by node id, until the chat box first draws them. */
	final Map<Integer, Object[]> byId = new LinkedHashMap<Integer, Object[]>() {
		@Override protected boolean removeEldestEntry(Map.Entry<Integer, Object[]> e) { return size() > 200; }
	};

	/**
	 * Chat text kept: colour and icon tags, and line breaks (a game message's <br>: "You eat the anglerfish.<br>It heals some health."
	 * is two lines in the chat box); with World Hider on, a world number anywhere in the text (tags can't split it) masks the line, all tags gone.
	 */
	static String chatText(String s) {
		var t = s == null ? null : s.replaceAll("<(?!/?col\\b|img=|br>)[^>]*>", "");
		if (t == null || !hw) return t;
		return worldIn(t) ? maskAll(t) : t;
	}

	/** A line with a world number in it, masked: every tag a space (the one form for any line), then every digit X, so no part of the number can survive however it was split. */
	static String maskAll(String t) {
		return t.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim().replaceAll("\\d", "X");
	}

	/**
	 * Whether a world number is anywhere in chat text, however tags or line breaks split it: the text with its tags taken out
	 * (joined: "w<col=ff0000>302"), with each tag a space ("World<br>301"), and each line on its own.
	 */
	static boolean worldIn(String t) {
		if (WORLD.matcher(t.replaceAll("<[^>]*>", "")).find() || WORLD.matcher(t.replaceAll("<[^>]*>", " ")).find()) return true;
		for (var line : t.split("<br>")) if (WORLD.matcher(line.replaceAll("<[^>]*>", "")).find()) return true;
		return false;
	}

	/** Lines until the chat box draws them, with the ticks looked: another plugin may paint them as they are drawn (drawn). */
	final Map<Object[], int[]> toDraw = new LinkedHashMap<Object[], int[]>() {
		@Override protected boolean removeEldestEntry(Map.Entry<Object[], int[]> e) { return size() > 60; }
	};

	/**
	 * cp: lines as the chat box drew them where a plugin painted them as drawn (the Anvil plugin's Supporter name colours, star,
	 * tenure badge and chat icon on a sender; a broadcast's or its own line's painted names): [type, name, text, drawn name or
	 * null, drawn text or null], the line named by its type, name and text as recorded. Looked for from the tick after the line
	 * (painted by then) for 3 ticks; only tags differ (colours, icons), never the words. Kept by its line's kind (cut).
	 */
	void drawn(Client c) {
		if (toDraw.isEmpty()) return;
		var area = c.getWidget(InterfaceID.Chatbox.SCROLLAREA);
		var kids = area == null || area.isHidden() ? null : area.getDynamicChildren();
		var rows = new HashMap<Integer, TreeMap<Integer, String>>();
		if (kids != null) for (var w : kids) { var t = w == null || w.isHidden() ? null : w.getText(); if (t != null && !t.isEmpty()) rows.computeIfAbsent(w.getOriginalY(), k -> new TreeMap<>()).put(w.getOriginalX(), t); }
		var rl = new ArrayList<List<String>>();
		for (var r : rows.values()) rl.add(new ArrayList<>(r.values()));
		for (var it = toDraw.entrySet().iterator(); it.hasNext(); ) {
			var e = it.next();
			if (e.getValue()[0]++ == 0) continue;
			Object[] got = null;
			for (var r : rl) if ((got = drawnAs(e.getKey(), r)) != null) break;
			if (got == null && e.getValue()[0] <= 3) continue;
			it.remove();
			if (got == null || got[3] == null && got[4] == null) continue;
			cp.add(got);
			var k = lineKinds.get(e.getKey());
			if (k != null) lineKinds.put(got, k);
		}
	}

	static final java.util.regex.Pattern HEAD = java.util.regex.Pattern.compile("^(\\s*\\[[^\\]]*\\])*\\s*((From|To)\\s+)?$"), ICON = java.util.regex.Pattern.compile("<img=(\\d{1,4})>");

	/** A chat box row (its texts left to right) as line {@code l} drawn: its cp entry, null when the row isn't that line. */
	static Object[] drawnAs(Object[] l, List<String> row) {
		if (row.isEmpty() || !(l[2] instanceof String)) return null;
		String name = l[1] instanceof String ? (String) l[1] : "", text = (String) l[2], msg = row.get(row.size() - 1);
		var vt = vis(text, null).trim();
		var vm = vis(msg, null);
		if (vt.isEmpty() || !vm.trim().endsWith(vt) || !HEAD.matcher(vm.substring(0, vm.lastIndexOf(vt))).matches()) return null;
		var vn = vis(name, null).trim();
		String dn = null, dt = null;
		if (!vn.isEmpty()) {
			// "[12:00] [Clan] <icons>Name<icon>:": the name from just after the groups (or From / To) to the colon, its tags kept.
			if (row.size() < 2) return null;
			var head = String.join("", row.subList(0, row.size() - 1));
			var at = new int[head.length()];
			var vh = vis(head, at);
			int colon = vh.lastIndexOf(':'), from = colon - vn.length();
			if (from < 0 || !vh.substring(colon + 1).trim().isEmpty() || !vh.startsWith(vn, from) || !HEAD.matcher(vh.substring(0, from)).matches()) return null;
			var d = tags(head.substring(from == 0 ? 0 : at[from - 1] + 1, at[colon]));
			if (!d.equals(name) && d.length() <= 600) dn = d;
		} else {
			// A line of its own (a broadcast, a game or plugin line): its words after any "[channel]" / "[time]" groups.
			var at = new int[msg.length()];
			var v = vis(msg, at);
			int k = v.lastIndexOf(vt);
			var d = chatText(msg.substring(k == 0 ? 0 : at[k - 1] + 1));
			if (!d.equals(text) && d.length() <= 800 && d.replaceAll("<[^>]*>", "").equals(text.replaceAll("<[^>]*>", ""))) dt = d;
		}
		return new Object[]{l[0], name, text, dn, dt};
	}

	/** Raw chat text's visible characters (tags out, nbsp as a space); {@code at}, when given, gets where each sits in the raw. */
	static String vis(String raw, int[] at) {
		var b = new StringBuilder(raw.length());
		for (int i = 0; i < raw.length(); i++) {
			char ch = raw.charAt(i);
			if (ch == '<') { int e = raw.indexOf('>', i); if (e < 0) break; i = e; continue; }
			if (at != null) at[b.length()] = i;
			b.append(ch == '\u00a0' ? ' ' : ch);
		}
		return b.toString();
	}

	/** ci: the chat icons (<img=n>) the recent lines and their drawn forms name, n -> {"$img": hash} (the site can't number a plugin's). */
	final TreeMap<String, Object> ci = new TreeMap<>();
	final Map<Integer, IndexedSprite> ciAt = new HashMap<>();

	/** Adds the icons recent lines name that aren't in ci yet (or changed under their number); whether any was. */
	boolean icons(IndexedSprite[] mod) {
		if (mod == null || toDraw.isEmpty() && cp.isEmpty()) return false;
		var added = false;
		var texts = new ArrayList<Object>();
		for (var l : toDraw.keySet()) { texts.add(l[1]); texts.add(l[2]); }
		for (var l : cp) { texts.add(l[3]); texts.add(l[4]); }
		for (var t : texts) {
			if (!(t instanceof String) || ((String) t).indexOf("<img=") < 0) continue;
			for (var m = ICON.matcher((String) t); m.find(); ) {
				int n = Integer.parseInt(m.group(1));
				var sp = n < mod.length ? mod[n] : null;
				if (sp == null || ciAt.get(n) == sp || ci.size() >= 64 && !ci.containsKey("" + n)) continue;
				ciAt.put(n, sp);
				ci.put("" + n, Map.of("$img", ih.computeIfAbsent(sp, k -> iconPng(sp))));
				added = true;
			}
		}
		return added;
	}

	/** A chat icon's pixels on its whole canvas (palette index 0 clear), hashed; its PNG kept within the plugin sprites' budget. */
	String iconPng(IndexedSprite sp) {
		int w = Math.max(sp.getOriginalWidth(), sp.getWidth()), ht = Math.max(sp.getOriginalHeight(), sp.getHeight()), sw = sp.getWidth();
		var px = new int[Math.max(1, w * ht)];
		var p = sp.getPixels();
		var pal = sp.getPalette();
		for (int i = 0; p != null && pal != null && i < p.length && sw > 0; i++) {
			int x = i % sw + sp.getOffsetX(), y = i / sw + sp.getOffsetY(), c = p[i] & 0xff;
			if (c != 0 && c < pal.length && x < w && y < ht) px[y * w + x] = pal[c] | 0xff000000;
		}
		var hash = TapeWriter.imageHash(Math.max(1, w), Math.max(1, ht), px);
		if (!ims.containsKey(hash) && w > 0 && ht > 0 && w <= 64 && ht <= 64 && psb < PSPRITE_BUDGET) try {
			var copy = new java.awt.image.BufferedImage(w, ht, java.awt.image.BufferedImage.TYPE_INT_ARGB);
			copy.setRGB(0, 0, w, ht, px, 0, w);
			var b = new ByteArrayOutputStream();
			if (javax.imageio.ImageIO.write(copy, "png", b)) { ims.put(hash, b.toByteArray()); psb += b.size(); }
		} catch (IOException x) {}
		return hash;
	}

	static final java.util.regex.Pattern WORLD = java.util.regex.Pattern.compile("(?i)\\b(w|world\\s*(?:-\\s*)?)\\d{3}\\b");

	/** The hub plugins the site draws (their hub names), and the RuneLite settings it reads. */
	static final List<String> DRAWN_HUB = List.of("world-hider", "target-true-tile", "better-npc-highlight", "cox-additions", "tile-packs", "prayer-markers", "custom-vital-bars",
		"chat-fade", "cox-qol", "crab-solver", "customizable-xp-drops", "thrall-helper", "tob-utilities", "tobqol", "tombs-of-amascut", "unpotted-reminder", "vengeance-helper",
		"wilderness-multi-lines", "line-markers", "amulet-of-bounty-alerter", "protect-item-notifier", "imbued-heart-notifier", "attacktimer", "timers-ca",
		"collection-log-luck");
	/**
	 * The config groups recorded (only these, never the whole config). "+": on by default; ":x:" is in the group's name but not its
	 * on/off key; "=key": the on/off key ("runelite.<key>plugin") when it isn't the group's; "*": a hub plugin's, left out until it has settings.
	 * A list, not a spaced string: a group's name may hold spaces.
	 */
	static final List<String> GROUPS = List.of("+groundMarker", "+npcindicators", "tileindicators", "objectindicators", "customcursor", "inventorytags", "+itemCharge",
		"+runepouch", "statusbars", "gpu", "+opponentinfo", "+MonsterHP", "+radiusmarker:s:", "npc:Un:aggroArea", "+mousehighlight", "interacthighlight", "+regenmeter",
		"+prayer", "+itemstat", "+runelite", "+playerindicators", "+worldhider", "+BetterNpcHighlight", "+targettruetile", "+vanguards=coxvanguards", "+tilepacks",
		"+tilePacks", "+CustomizableXPDrops", "+chatfade", "+prayermarkers", "+grounditems", "*+tobqol=theatreqol", "*+tobutilities", "*+tombsofamascut", "*+CoxAdditions",
		"*+thieving=coxthieving", "*+coxtimers", "*+crabsolver", "+party=party2", "xpglobes", "*+tictac7x-charges=tictac7xcharges", "chatfilter", "stretchedmode",
		"*+Custom Vital Bars=customvitalbars", "*+thrallhelper", "*+vengeancehelper", "*+unpottedreminder", "timestamp", "keyremapping", "+clanchat=chatchannel",
		"fpscontrol=fps", "*+wildernesslines", "*+linemarkers=linemarker", "*+amuletOfBounty=amuletofbountyalerter", "*+protectitemnotify", "*+example=imbuedheartnotifier", "*+attacktimermetronome", "entityhider",
		"+agility", "*+timersCaKat=timersca", "*+collectionlogluck", "+poh");
	/**
	 * Per group, the keys recorded: those the site's renderer reads (src/lib/replay3d/overlays), nothing else. A group not here records
	 * only that it's on. Chat Filter's and Chat Fade's word, name and regex lists and Party's party id are never among them.
	 */
	static final Map<String, java.util.regex.Pattern> KEYS = keys(
		"BetterNpcHighlight", "globalFillColor|globalTileColor|highlightPets|ignoreDeadNpcs|outlineFeather|(hull|outline|tile|trueTile|swTile|swTrueTile)(Highlight|Ids|Names|UseGlobalColor|Lines|Color|FillColor|Width)|preset(Fill)?Color[1-5]",
		"CoxAdditions", "bigMuttaHp|iceDemonHp|instanceTimer|olmSide|olmSideColor|olmSideColorMode|overlayFontBackground|overlayFontType|panelFontType|showPanel|smallMuttaHp|vangInfobox",
		"Custom Vital Bars", "ActiveColour|BackgroundColour|EnvenomedColour|FullnessDirection|GlowThresholdMode|GlowThresholdValue|IconOffsetX|IconOffsetY|IconPosition|IconScale|MainColour|OutlineProgressSelection|OutlineProgressThreshold|OutlineThickness|PoisonedColour|TextColour|TextOffsetY|TextOutline|TextPosition|show(Hitpoints|Prayer|Energy|Special)|(hitpoints|prayer|energy|special)(FramesColour|TextFormat|TexFormat|TextOffsetX|textOffsetX|ActiveColour|BackgroundColour|EnvenomedColour|FullnessDirection|GlowThresholdMode|GlowThresholdValue|IconOffsetX|IconOffsetY|IconPosition|IconScale|MainColour|OutlineProgressSelection|OutlineProgressThreshold|OutlineThickness|PoisonedColour|Size|TextColour|TextOffsetY|TextOutline|TextPosition)|hide(Hitpoints|Prayer|Energy|Special)(AfterCombatDelay|WhenSidebarPanelClosed)|hideWhenLargeInterfacePanelsOpen",
		"CustomizableXPDrops", "attachToPlayer|attachToTarget|fadeOut|framesPerDrop|grouped|groupedDelay|iconSizeOverride|neverGroupPredictedHit|predictedHitColor|predictedHitColorOverride|predictedHitIcon|predictedHitModifiers|predictedHitPrefix|predictedHitSuffix|showIcons|showPredictedHit|skillsToFilter|skillsToFilterForPredictedHits|useCustomizableXpDrops|xDirection|xPixelsPerSecond|xpDropBackground|xpDropCenterOn|xpDropColor|xpDropColorMage|xpDropColorMelee|xpDropColorRange|xpDropFontType|xpDropForceCentered|xpDropOverlayPriority1|xpDropPrefix|xpDropSuffix|xpDropsHideVanilla|xpMultiplier|yDirection|yPixelsPerSecond",
		"MonsterHP", "HPHeight|aboveHPBar|appendPercentSymbol|customFont|decimalHp|fontBackground|fontName|fontOutlineColor|fontOutlineSize|fontShadowSize|fontSize|fontStyle|gradientHP|gradientHPColorA|gradientHPColorB|hideDeath|lowHPColor|lowHPThreshold|normalHPColor|npcHideFull|npcIdToShowHp|npcShowAll|npcShowAllBlacklist|npcToShowHp|numericHealth|showOverlay|stackHp|useLowHP",
		"agility", "showClickboxes|overlayColor|highlightMarks|markHighlight|highlightPortals|portalsHighlight|highlightShortcuts|trapOverlay|trapHighlight|highlightStick|stickHighlightColor|highlightSepulchreObstacles|highlightSepulchreSkilling|highlightSepulchreNpcs|sepulchreHighlightColor",
		"chatfade", "allowOnlyMatching|anchoredOverlay|bottomPadding|broadcastColor|clanChatColor|collapseGameMessages|collapsePlayerMessages|collectionLogColor|colorizeNpcNames|colorizeUsernames|displayDuration|examineColor|fadeDuration|filterGameChat|filterType|fontType|friendsChatColor|gameMessageColor|gimChatColor|guestChatColor|hideWhenDialogOpen|highValueColor|highValuePrice|highlightCollectionLog|highlightLootValue|insaneValueColor|insaneValuePrice|lineSpacing|lowValueColor|lowValuePrice|maxMessageWidth|maxMessages|mediumValueColor|mediumValuePrice|newestFirst|notificationColor|npcDialogueColor|npcNameColor|onlyWhenCollapsed|preserveInlineColors|privateChatColor|publicChatColor|showBroadcasts|showClanChat|showExamineMessages|showFriendsChat|showGIMChat|showGameMessages|showGuestClanChat|showNpcDialogue|showPmDirection|showPrivateChat|showPublicChat|showTradeMessages|tradeColor|useOriginalColors|usernameColor|watchedDuration|wrapIndent|wrapMessages|xOffset|yOffset",
		"chatfilter", "filterType|filterFriends|filterFriendsChat|filterClanChat|filterGameChat|collapseGameChat|collapsePlayerChat|maxRepeatedPublicChats|stripAccents",
		"crabsolver", "borderWidth|displayColor|displayStyle|fillOpacity|markTiles",
		"customcursor", "cursorStyle",
		"gpu", "expandedMapLoadingChunks|anisotropicFilteringLevel|antiAliasingMode|brightTextures|colorBlindMode|drawDistance|fogDepth|smoothBanding|uiScalingMode",
		"groundMarker", "borderWidth|fillOpacity|markerColor|region_\\d{1,6}",
		"grounditems", "defaultColor|dontHideUntradeables|groundItemTimers|hiddenColor|hiddenItems|hideUnderValue|highlightTiles|highlightValueCalculation|highlightedColor|highlightedItems|itemHighlightMode|ownershipFilterMode|priceDisplayMode|showHighlightedOnly|textOutline|(low|medium|high|insane)Value(Price|Color)|highlight_\\d{1,6}",
		"interacthighlight", "borderWidth|npcAttackHighlightColor|npcAttackHoverHighlightColor|npcHoverHighlightColor|npcInteractHighlightColor|npcShowHover|npcShowInteract|outlineFeather",
		"inventorytags", "fillOpacity|showTagFill|showTagOutline|showTagUnderline|tag_\\d{1,6}",
		"timestamp", "format|opaqueTimestamp|transparentTimestamp",
		"timersCaKat", "displayTicksRemaining|(duke|leviathan|vardorvis|whisperer|muspah|zulrah|vorkath|hespori|grotesque|hydra|hueycoatl|yama|amoxliatl|araxxor|maggotking|titans|madangel)Show|showYamaSplits|showMinionSplits|showDukeTicksToRespawn|dukeTime|prepTime|hueycoatl|araxxorStop|maggotKingInstanceKills|maggotKingExpectedKillTime|maggotCaKills",
		"clanchat", "joinLeaveTimeout|clanChatShowJoinLeave",
		"itemstat", "consumableStats|equipmentStats|showWeight|alwaysShowBaseStats|relative|absolute|theoretical|colorBetterUncapped|colorBetterSomecapped|colorBetterCapped|colorNoChange|colorWorse",
		"itemCharge", "lowWarning|lowWarningColor|veryLowWarning|veryLowWarningColor|show\\w{1,40}(Charges|Count|Doses)|amuletOfBounty|amuletOfChemistry|bindingNecklace|bloodEssence|braceletOfClay|braceletOfSlaughter|chronicle|dodgyNecklace|expeditiousBracelet|explorerRing|ringOfForging",
		"mousehighlight", "chatboxTooltip|disableSpellbooktooltip|uiTooltip",
		"npcUnaggroArea", "center[12]|hideIfOutOfCombat|npcAggroAreaColor|npcUnaggroAlwaysActive|npcUnaggroAreaColor|npcUnaggroNames|npcUnaggroShowAreaLines",
		"npcindicators", "borderWidth|drawMinimapNames|drawNames|fillColor|highlightHull|highlightOutline|highlightSouthWestTile|highlightSouthWestTrueTile|highlightTile|highlightTrueTile|ignoreDeadNpcs|ignorePets|npcColor|npcToHighlight|outlineFeather|(highlightcolor|tagstyle)_\\d{1,6}",
		"objectindicators", "borderWidth|highlightClickbox|highlightHull|highlightOutline|highlightTile|markerColor|region_\\d{1,6}",
		"opponentinfo", "hitpointsDisplayStyle|showOpponentHealthOverlay",
		"party", "statusOverlayHealth|statusOverlayPrayer|statusOverlayRenderSelf|statusOverlaySpec|statusOverlayStamina",
		"playerindicators", "clanChatMemberColor|clanMemberColor|clanMenuIcons|clanchatMenuIcons|drawMinimapNames|drawPlayerTiles|friendNameColor|highlightClanMembers|highlightFriends|highlightFriendsChat|highlightOthers|highlightPartyMembers|highlightSelf|highlightTeamMembers|nonClanMemberColor|ownNameColor|partyMemberNameColor|playerNamePosition|teamMemberColor",
		"prayermarkers", "markers",
		"radiusmarkers", "aggressionColour|aggressionVisible|attackColour|attackRadius|attackType|attackVisible|borderWidth|huntColour|huntRadius|huntVisible|includeAggressionRange|includeAttackRange|includeHuntRange|includeInteractionRange|includeMaxRange|includeRetreatInteractionRange|includeWanderRange|interactionColour|interactionRadius|interactionVisible|markers|maxColour|maxRadius|maxVisible|retreatInteractionColour|retreatInteractionVisible|spawnColour|spawnVisible|wanderColour|wanderRadius|wanderVisible",
		"regenmeter", "showHitpoints|showSpecial|showWhenNoChange",
		"runepouch", "fontcolor|runePouchOverlayMode",
		"statusbars", "barWidth|enableCounter|enableRestorationBars|enableSkillIcon|hideAfterCombatDelay|leftBarMode|rightBarMode",
		"stretchedmode", "keepAspectRatio|increasedPerformance|integerScaling|scalingFactor",
		"targettruetile", "borderlength|bordersize|borderstyle|cornercolor|cornersize|inherittagged|largeonly|multipletargets|showcorner|targettimeout|tilecolor|tilefillcolor",
		"thieving", "grubRate|gumdropFactor|highlightBats",
		"thrallhelper", "thrallEnabled|thrallTimeoutSeconds|onlyArceuus|reminderStyle|customText|shouldFlash|flashColor1|flashColor2|reminderRegex|hiderRegex|matchGameMessagesOnly|(deathCharge|markOfDarkness|wardOfArceuus|shadowVeil|corruption|charge|vengeance|vileVigour|magicImbue)(Enabled|TimeoutSeconds|ReminderStyle|CustomText|ShouldFlash|Color|FlashColor|NotifyRegex|RemoveRegex|MatchGameMessagesOnly|Only(Arceuus|Standard|Lunar))",
		"tilePacks", "packs|pack_\\d{1,9}",
		"tileindicators", "currentTileBorderWidth|currentTileFillColor|destinationTileBorderWidth|destinationTileFillColor|highlightCurrentColor|highlightCurrentTile|highlightDestinationColor|highlightDestinationTile|highlightHoveredColor|highlightHoveredTile|hoveredTileBorderWidth|hoveredTileFillColor",
		"tilepacks", "borderWidth|fillOpacity|hidePlugin|overrideColor|overrideColorActive|overrideOpacity|overrideOpacityMode|showLabels",
		"tobqol", "fontSize|fontType|maiden30sColor|maiden50sColor|maiden70sColor|maidenCrabHPDisplayType|maidenCrabProcDisplay",
		"tobutilities", "bloatFloorColor|hideBloatFloor",
		"tombsofamascut", "hetBeamTimerEnable|hetSolverEnable|hetSolverPremoveMode",
		"unpottedreminder", "alertDisplayMode|alertMessage|alertWhenNotInteracting|enableMagic|enableMelee|enableRanged|experienceThreshold|flashColor1|flashColor2|magicBoostThreshold|meleeAlertStyle|meleeBoostThreshold|onlyInInstances|rangedBoostThreshold|shouldFlash|showOverlay|timeout|useVialIcon",
		"vanguards", "fontSize|heightOffset|highlight|mageColor|meleeColor|rangeColor|showHps",
		"vengeancehelper", "onlyLunar|shouldFlash|vengeanceTimeoutSeconds",
		"prayer", "prayerFlickLocation|prayerFlickColor|prayerFlickAlwaysOn",
		"fpscontrol", "drawFps|limitFps",
		"wildernesslines", "onlyShowInWilderness|multiLinesColor|showSpearLines|spearLinesColor|show20Line|twentyLineColor|show30Line|thirtyLineColor",
		"linemarkers", "markers",
		"amuletOfBounty", "onlyActiveNearAllotment|highlightAmuletOfBountyInInventory",
		"protectitemnotify", "scale|pvponly",
		"entityhider", "hide(Players2?D?|PartyMembers|Friends|ClanMates|ClanChatMembers|Ignores|LocalPlayer(2D)?|NPCs(2D)?|WorldEntities|Pets|Attackers|Projectiles|DeadNpcs|Thralls|RandomEvents)",
		"example", "highlightColor|fillHeart|fillHeartOpacity|outlineHeart",
		"attacktimermetronome", "showTick|fontSize|countColor|lastColor|fontType|ticksPosition|tickHeightOffset|useZeroBasedTickCount|onlyCountLostTicks|maximumLostTicks|lostTickColor",
		// Collection Log Luck: its label switches and the numbers its maths reads (raid points, contribution, kills before a buff).
		"collectionlogluck", "hide_personal_luck_calculation|show_luck_(text|background)_on_collection_log|replace_percentile_with_drycalc_number|barrows_bolt_racks_enabled|avg_[a-z_]{1,40}|num_[a-z_]{1,40}|[a-z]{1,10}_toa_unique_chance|fractured_archive_unique_chance|[a-z_]{1,30}_kc_pre_(d_pick_)?buff2?|sarachnis_kc_before_pristine_spider_silk|demonic_brutus_kc",
		"poh", "show(Portals|Altar|Glory|RepairStand|Pools|ExitPortal|Spellbook|JewelleryBox|MagicTravel|PortalNexus|DigsitePendant|XericsTalisman|MythicalCape)",
		"xpglobes", "alignOrbsVertically|enableCustomArcColor|hideMaxed|Orb duration|Orb size|Progress arc color|Progress arc width|Progress orb background color|Progress orb outline color"
);

	static Map<String, java.util.regex.Pattern> keys(String... kv) {
		var m = new HashMap<String, java.util.regex.Pattern>();
		for (int i = 0; i < kv.length; i += 2) m.put(kv[i], java.util.regex.Pattern.compile(kv[i + 1]));
		return m;
	}

	/** The recorded groups' names. */
	static final Set<String> GROUP_NAMES = GROUPS.stream().map(e -> e.split("=", 2)[0].replaceAll("[*+:]", "")).collect(java.util.stream.Collectors.toSet());
	/**
	 * vb's vars always read: house building mode; xp drops on, weapon category, autocast defence; CoX in raid, party size (and scaled),
	 * challenge mode; ToB orbs; HP bar base; stamina; vengeance (2450, 2451); the reminder plugins' spell and boost state; varp 272 (~);
	 * the chatbox's transparency (4608) and its scrollbar side (6374); the attack style (varp 43: Attack Timer Metronome's rapid);
	 * "Split friends private chat" (varp 287) and the split chat's colour setting (varp 3008), where the site draws private messages;
	 * the health hud's NPC (varp 1683) and the boss health overlay switch (varbit 12389), Opponent Information's hasHpHud.
	 */
	static final List<Integer> BASE_VARS = List.of(2176, 4702, 357, 2668, 5432, 5424, 9540, 6385, 6442, 6443, 6444, 6445, 6446, 6100, 25,
		2450, 2451, 12290, 12138, 12288, 12292, 12293, 12414, 5438, 12867, ~272, 4608, 6374, 5963, ~43, ~287, ~3008, ~1683, 12389);
	/** Party members' synced stats (the Party plugin's), set by the plugin. */
	volatile net.runelite.client.party.PartyService party;

	/** Entity Hider's thralls and random event NPCs (EntityHiderPlugin.THRALL_IDS, RANDOM_EVENT_NPC_IDS). */
	static final Set<Integer> EH_THRALLS = Set.of(10878, 10879, 10880, 10881, 10882, 10883, 10884, 10885, 10886, 15701, 15702, 15703, 15704, 15705, 15706, 15707, 15708, 15709);
	static final Set<Integer> EH_RANDOM = Set.of(6747, 5426, 307, 314, 322, 6749, 390, 6754, 6744, 6748, 5429, 5430, 5431, 5432, 312, 13445, 13446, 13443, 13444, 326, 327, 5438, 5441,
		6746, 5437, 5440, 6750, 6751, 6752, 6753, 5436, 5439, 380, 6738, 6755, 375, 376, 5510, 6743, 12551, 12552);

	/** Entity Hider's verdict on an actor: 1 its model hidden, 2 its 2D (overheads, bar, hitsplats) hidden. */
	static int ehVerdict(Map<String, String> rl, boolean npc, boolean local, int id, boolean attacksMe, int facts) {
		return (ehDraw(rl, npc, local, id, attacksMe, facts, false) ? 0 : 1) | (ehDraw(rl, npc, local, id, attacksMe, facts, true) ? 0 : 2);
	}

	/** EntityHiderPlugin.shouldDraw (RuneLite, BSD-2-Clause) on the recorded settings, RuneLite's defaults when not stored. */
	static boolean ehDraw(Map<String, String> rl, boolean npc, boolean local, int id, boolean attacksMe, int f, boolean ui) {
		if (!npc) {
			if ((f & EH_NONAME) != 0) return true;
			if (local) return !ehOn(rl, ui ? "hideLocalPlayer2D" : "hideLocalPlayer", false);
			if (attacksMe && ehOn(rl, "hideAttackers", false)) return false;
			if ((f & EH_PARTY) != 0) return !ehOn(rl, "hidePartyMembers", false);
			if ((f & EH_FRIEND) != 0) return !ehOn(rl, "hideFriends", false);
			if ((f & EH_FC) != 0) return !ehOn(rl, "hideClanMates", false);
			if ((f & EH_CLAN) != 0) return !ehOn(rl, "hideClanChatMembers", false);
			if ((f & EH_IGNORED) != 0) return !ehOn(rl, "hideIgnores", false);
			return !ehOn(rl, ui ? "hidePlayers2D" : "hidePlayers", true);
		}
		boolean n = ehOn(rl, "hideNPCs", false), n2 = ehOn(rl, "hideNPCs2D", false);
		if ((f & EH_PET) != 0) return !ehOn(rl, "hidePets", false);
		// Dead NPCs can be interacting too, so this comes first.
		if ((f & EH_DYING) != 0 && ehOn(rl, "hideDeadNpcs", false)) return false;
		if (attacksMe) {
			boolean b = ehOn(rl, "hideAttackers", false);
			if (n2 || n) b &= ui ? n2 : n;
			return !b;
		}
		if (EH_THRALLS.contains(id)) return !ehOn(rl, "hideThralls", false);
		if (EH_RANDOM.contains(id)) return !ehOn(rl, "hideRandomEvents", false);
		return !(ui ? n2 : n);
	}

	/** NpcUtil.isDying (Entity Hider's dead NPCs), set by the plugin. */
	volatile java.util.function.Predicate<NPC> dying;

	/** Entity Hider facts (never sent; ehVerdict reads them): a player 1 friend, 2 friends chat member, 4 clan member, 8 ignored, 16 party member, 128 no name (always drawn); an NPC 32 someone else's pet, 64 dying. */
	static final int EH_FRIEND = 1, EH_FC = 2, EH_CLAN = 4, EH_IGNORED = 8, EH_PARTY = 16, EH_PET = 32, EH_DYING = 64, EH_NONAME = 128;

	/** An Entity Hider setting as recorded in rl, its default when not stored. */
	static boolean ehOn(Map<String, String> rl, String k, boolean def) { var v = rl.get("entityhider." + k); return v == null ? def : "true".equals(v); }

	/** What Entity Hider (EntityHiderPlugin.shouldDraw) looks up of an actor beyond its id and whom it attacks: see EH_*. The local player has none. */
	static int hiderFacts(Actor a, Player me, NPC follower, java.util.function.Predicate<NPC> dying, java.util.function.Predicate<String> party, java.util.function.Predicate<String> ignored) {
		if (a == me) return 0;
		if (a instanceof Player) {
			var p = (Player) a;
			var nm = p.getName();
			if (nm == null) return EH_NONAME;
			return (p.isFriend() ? EH_FRIEND : 0) | (p.isFriendsChatMember() ? EH_FC : 0) | (p.isClanMember() ? EH_CLAN : 0) | (party.test(nm) ? EH_PARTY : 0) | (ignored.test(nm) ? EH_IGNORED : 0);
		}
		if (a instanceof NPC) {
			var n = (NPC) a;
			var comp = n.getComposition();
			return (comp != null && comp.isFollower() && n != follower ? EH_PET : 0) | (dying.test(n) ? EH_DYING : 0);
		}
		return 0;
	}

	/** 1 while Party is on and you're in a party with at least one other member; 0 otherwise. Nobody else's data is read. */
	static int inParty(net.runelite.client.party.PartyService ps, boolean on) {
		return ps != null && on && ps.isInParty() && ps.getMembers().size() > 1 ? 1 : 0;
	}
	/** The absolute xp last sent, per skill (xa). */
	int[] xa;
	/** Item Charges Improved's charges as read with the settings (ichNow), and as last sent (ichAt; null: send them all). */
	volatile Map<String, Integer> ichNow;
	/**
	 * cxt [ms, running]: the tick (its frame's ms) of the last chat message CoX QoL starts its instance timer on (1:
	 * "Inviting party...", "Your party has entered the dungeons! ...") or stops it on (0: the raid begun, kicked, the
	 * raid started without you, no longer the leader). Only that fact, never the line (one names the party's leader).
	 * Sent when it changes, so a key frame carries it: a replay or live join that starts after the message still
	 * counts the timer (the site's overlays/hubx/coxQol). Its 5, 4..0, 3..0 count is the plugin's, worked out there.
	 */
	long[] cxt;
	int cxtSaid = -1;
	/**
	 * gsn [left LOGGED_IN, HOPPING, LOGIN_SCREEN]: how often the game state stepped to each since Reel started (leaving LOGGED_IN:
	 * any other state, a map LOADING the most). The plugins the site redraws forget on those steps (Collection Log Luck on a hop
	 * or logout, Timers CA's Vardorvis on any of them), so the site forgets where the counts step. Counts only, never a world.
	 * pan: how many times the client made animation 11700 (PostAnimation, the Hueycoatl's head rising): Timers CA's head split
	 * starts on that, not on the NPC's animation. Both sent when they change, so a key frame carries them.
	 * ad (this tick's): [npc key..] of the NPCs that died (ActorDeath: their health bar at 0), Timers CA's Vorkath isDead.
	 * agq, while the Agility plugin is on: what its gated shortcuts check (AgilityShortcut.matches), see agilityGates.
	 */
	final int[] gsn = new int[3];
	int pan;
	List<String> ad;

	/** A game state the client stepped to (GameStateChanged). */
	synchronized void gameState(GameState gs) {
		if (gs != GameState.LOGGED_IN) gsn[0]++;
		if (gs == GameState.HOPPING) gsn[1]++;
		if (gs == GameState.LOGIN_SCREEN) gsn[2]++;
	}

	/** The client made an animation (PostAnimation): 11700's are counted (pan). */
	synchronized void madeAnimation(int id) { if (id == 11700) pan++; }

	/** An actor died (ActorDeath): an NPC's key goes in this tick's ad. */
	synchronized void died(Actor a) { if (a instanceof NPC && ad.size() < 50) ad.add(key(a, null)); }

	/**
	 * The Agility plugin's shortcut gates (AgilityShortcut.matches), those values only: [Garden of Tranquillity finished (Varrock
	 * castle trellis), Sins of the Father finished (Darkmeyer wall rocks), varbit 15720 (Wyrmscraig cliff rocks), 15445 (Vampyrium
	 * pillar), 4441 and 5023 (Mausoleum bridge)]. The Weiss fence follows its multiloc's var, already in vb.
	 */
	static int[] agilityGates(Client c) {
		int garden = 0, sins = 0;
		try {
			garden = Quest.GARDEN_OF_TRANQUILLITY.getState(c) == QuestState.FINISHED ? 1 : 0;
			sins = Quest.SINS_OF_THE_FATHER.getState(c) == QuestState.FINISHED ? 1 : 0;
		} catch (RuntimeException e) {
			// A quest script the client can't run now: taken as not finished, as the plugin would read it.
		}
		return new int[]{garden, sins, c.getVarbitValue(15720), c.getVarbitValue(15445), c.getVarbitValue(4441), c.getVarbitValue(5023)};
	}
	Map<String, Integer> ichAt;

	/** The most charge keys sent (the plugin knows a few hundred items). */
	static final int MAX_CHARGES = 600;
	static final java.util.regex.Pattern CHARGE_KEY = java.util.regex.Pattern.compile("[a-z0-9_]{1,60}"), CHARGE_VALUE = java.util.regex.Pattern.compile("-?\\d{1,9}");

	/**
	 * ich: Item Charges Improved's (tictac7x-charges) stored charges, key -> charges: only its keys holding a whole number
	 * ("tumekens_shadow" -> 2300; -1 unknown, -2 unlimited), never its switches, storages or statuses. The site maps items to keys.
	 */
	static Map<String, Integer> charges(java.util.function.BinaryOperator<String> get, java.util.function.Function<String, List<String>> keysOf) {
		var out = new TreeMap<String, Integer>();
		for (var k : keysOf.apply("tictac7x-charges.")) {
			var s = k.substring("tictac7x-charges.".length());
			if (out.size() >= MAX_CHARGES || !CHARGE_KEY.matcher(s).matches() || s.endsWith("_infobox") || s.endsWith("_overlay")) continue;
			var v = get.apply("tictac7x-charges", s);
			if (v != null && CHARGE_VALUE.matcher(v.trim()).matches()) out.put(s, Integer.parseInt(v.trim()));
		}
		return out;
	}
	/** grp: what was hashed last ("party|instance") and the hashes; each boss's last phase by key; this tick's phase changes. */
	String grpIn;
	Object[] grp;
	Map<String, Integer> phases = new HashMap<>();
	List<Object[]> ph = L();
	/**
	 * The party's shared nonce (32 hex: 16 random bytes): the first member without one makes it and sends it over the party
	 * (ReelPlugin.AnvilReelPartyNonce), and everyone keeps the lowest seen, so one party hashes the same. Cleared on a party change.
	 */
	volatile String nonce;

	/** A nonce heard from the party (or made here): kept when it is well formed and lower than the one held. */
	synchronized boolean adopt(String n) {
		if (n == null || !n.matches("[0-9a-f]{32}") || nonce != null && n.compareTo(nonce) >= 0) return false;
		nonce = n;
		return true;
	}

	/** ov: the overlays RuneLite draws now (set by the plugin: overlays(..)). */
	java.util.function.Supplier<List<String>> overlays;

	/**
	 * ov: of RuneLite's overlays, those whose plugin is on and that drew (bounds with an area, or placed in the scene,
	 * where an overlay draws without a size): "plugin name/overlay name", sorted, each once, at most 60 of 64 characters.
	 * Names only: never what an overlay shows.
	 */
	static List<String> overlays(net.runelite.client.ui.overlay.OverlayManager om, java.util.function.Predicate<net.runelite.client.plugins.Plugin> on) {
		var out = new TreeSet<String>();
		om.anyMatch(o -> {
			var p = o.getPlugin();
			var b = o.getBounds();
			if (p != null && out.size() < 60 && b != null && (!b.isEmpty() || o.getPosition() == net.runelite.client.ui.overlay.OverlayPosition.DYNAMIC) && on.test(p)) {
				var d = p.getClass().getAnnotation(net.runelite.client.plugins.PluginDescriptor.class);
				var n = ((d == null ? p.getClass().getSimpleName() : d.name()) + "/" + o.getName()).replaceAll("[^\\w ./()'-]", "");
				out.add(n.length() > 64 ? n.substring(0, 64) : n);
			}
			return false;
		});
		return new ArrayList<>(out);
	}

	/** "party|instance" as grp sends it: each part hashed (16 hex), "" for none. */
	static Object[] grp(String in) { return Arrays.stream(in.split("\\|", -1)).map(v -> v.isEmpty() ? "" : TapeWriter.sha256(("anvil:" + v).getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 16)).toArray(); }
	/** NPC id to boss phase (1 first): rows {phase, ids..}, the forms a boss takes as its fight goes on. */
	static final Map<Integer, Integer> PHASES = new HashMap<>();
	static {
		for (int[] r : new int[][]{
			// Maiden 100/70/50/30 (normal, story, hard)
			{1, 8360, 10814, 10822}, {2, 8361, 10815, 10823}, {3, 8362, 10816, 10824}, {4, 8363, 10817, 10825},
			// Verzik P1, P2, P3 (normal, story, hard)
			{1, 8370, 10831, 10848}, {2, 8372, 10833, 10850}, {3, 8374, 10835, 10852},
			// The Nightmare and Phosani's
			{1, 9425, 9416}, {2, 9426, 9417}, {3, 9427, 9418},
			// Alchemical Hydra: green, blue, red, enraged
			{1, 8615}, {2, 8619}, {3, 8620}, {4, 8621},
			// Kalphite Queen: crawling, flying
			{1, 963}, {2, 965},
			// Phantom Muspah: ranged and melee, shielded, final
			{1, 12077, 12078}, {2, 12079}, {3, 12080},
			// The Wardens: P1 (obelisk), P2, P3
			{1, 11748, 11749}, {2, 11753, 11754, 11755, 11756, 11757, 11758}, {3, 11761, 11762, 11763, 11764},
			// Akkha: styles, then enraged
			{1, 11790, 11791, 11792}, {2, 11795},
			// Abyssal Sire: stasis, puppet, wandering
			{1, 5887, 5888}, {2, 5889}, {3, 5890, 5891}})
			for (int i = 1; i < r.length; i++) PHASES.put(r[i], r[0]);
	}

	/** Of GROUPS, those on: "group" -> "on", and each of its settings ("group.key" -> value), markers of the loaded regions only. */
	static Map<String, String> groups(java.util.function.BinaryOperator<String> get, java.util.function.Function<String, List<String>> keysOf, Set<String> regions) {
		var rl = new TreeMap<String, String>();
		for (var e : GROUPS) {
			var sp = e.split("=", 2);
			var g = sp[0].replaceAll("[*+:]", "");
			var on = sp.length > 1 ? sp[1] : sp[0].replaceAll("[*+]|:.*:", "").toLowerCase();
			var allow = "runelite".equals(g) ? RUNELITE_KEYS : KEYS.get(g);
			if (!Boolean.parseBoolean(Objects.toString(get.apply("runelite", on + "plugin"), "" + e.contains("+")))) continue;
			var keys = keysOf.apply(g + ".");
			if (e.startsWith("*") && keys.isEmpty()) continue;
			rl.put(g, "on");
			// Only the keys the site's renderer reads: never a list, a party id or anything else a group keeps.
			for (var k : keys) { var s = k.substring(g.length() + 1); if (allow != null && allow.matcher(s).matches() && (!s.startsWith("region_") || regions.contains(s))) rl.put(k, "linemarkers.markers".equals(k) ? lines(get.apply(g, s), regions) : get.apply(g, s)); }
		}
		return rl;
	}

	/**
	 * Line Markers' lines as the site draws them: of its visible groups, the lines in the loaded regions (at most 500), each
	 * [x, y, plane, edge (WEST, EAST, SOUTH, NORTH), width, colour ARGB]. Never a group's name, nor lines elsewhere.
	 */
	static String lines(String json, Set<String> regions) {
		var out = new com.google.gson.JsonArray();
		try {
			for (var g : new com.google.gson.JsonParser().parse(json).getAsJsonArray()) {
				var o = g.getAsJsonObject();
				if (!o.has("lines") || !o.has("name") || !o.has("visible") || !o.get("visible").getAsBoolean()) continue;
				for (var e : o.getAsJsonArray("lines")) {
					var l = e.getAsJsonObject();
					var at = l.getAsJsonObject("location");
					int x = at.get("x").getAsInt(), y = at.get("y").getAsInt(), edge = List.of("WEST", "EAST", "SOUTH", "NORTH").indexOf(l.get("edge").getAsString());
					var c = l.get("colour");
					if (out.size() >= 500 || edge < 0 || !regions.contains("region_" + ((x >> 6) << 8 | y >> 6))) continue;
					var hex = c.isJsonPrimitive() ? c.getAsString().replace("#", "") : null;
					var r = new com.google.gson.JsonArray();
					for (Number n : new Number[]{x, y, at.get("plane").getAsInt(), edge, l.get("width").getAsDouble(),
						hex == null ? c.getAsJsonObject().get("value").getAsInt() : (int) Long.parseLong(hex.length() == 6 ? "ff" + hex : hex, 16)}) r.add(n);
					out.add(r);
				}
			}
		} catch (RuntimeException x) { return "[]"; }
		return out.toString();
	}

	/** Chat text with its colour and icon tags only. */
	static String tags(String s) { return s == null ? null : s.replaceAll("<(?!/?col\\b|img=)[^>]*>", ""); }
	static final java.util.regex.Pattern RUNELITE_KEYS = java.util.regex.Pattern.compile("fontType|tooltipFontType|infoboxFontType|tooltipPosition|infoBoxVertical|infoBoxSize|infoBoxTextOutline|overlayBackgroundColor|interfaceFontType|[\\w$-]{1,60}_(preferred(Location|Position|Size|Color)|origin[XY])|(gpu|grounditems|worldhider|targettruetile|betternpchighlight|coxvanguards|tilepacks|prayermarkers|customvitalbars|coxthieving|coxadditions|chatfade|theatreqol|tombsofamascut|crabsolver|tobutilities|xpglobes|customizablexpdrops|unpottedreminder|vengeancehelper|thrallhelper|party|prayer|fps|wildernesslines|linemarker|amuletofbountyalerter|protectitemnotify|imbuedheartnotifier|attacktimermetronome|agility|timersca|collectionlogluck)plugin2?");
	/**
	 * Friends chat, clan, guest clan and group iron lines, chat and notices both: left out of a public live stream by default.
	 * By the enum, not the number (GIM chat, GIM notices and UNKNOWN all report -1).
	 */
	static final Set<ChatMessageType> GROUP_CHAT = EnumSet.of(ChatMessageType.FRIENDSCHAT, ChatMessageType.FRIENDSCHATNOTIFICATION, ChatMessageType.CHALREQ_FRIENDSCHAT,
		ChatMessageType.CLAN_CHAT, ChatMessageType.CLAN_MESSAGE, ChatMessageType.CLAN_GUEST_CHAT, ChatMessageType.CLAN_GUEST_MESSAGE, ChatMessageType.CHALREQ_CLANCHAT,
		ChatMessageType.CLAN_CREATION_INVITATION, ChatMessageType.CLAN_GIM_CHAT, ChatMessageType.CLAN_GIM_MESSAGE, ChatMessageType.CLAN_GIM_FORM_GROUP, ChatMessageType.CLAN_GIM_GROUP_WITH);
	/** Each recorded chat line's kind (by identity: the tape's own entries). */
	final Map<Object[], String> lineKinds = Collections.synchronizedMap(new WeakHashMap<>());

	/**
	 * A chat type's switch on the site's "What chat shows on stream" (its lib/chatShowRules CHAT_KINDS): public,
	 * clan, friends, gim, private, trade or game. By the enum, so GIM's -1 and UNKNOWN's -1 stay apart.
	 */
	static String kind(ChatMessageType t) {
		switch (t) {
			case MODCHAT: case PUBLICCHAT: case AUTOTYPER: case MODAUTOTYPER: return "public";
			case FRIENDSCHAT: case FRIENDSCHATNOTIFICATION: case CHALREQ_FRIENDSCHAT: return "friends";
			case CLAN_GIM_CHAT: case CLAN_GIM_MESSAGE: case CLAN_GIM_FORM_GROUP: case CLAN_GIM_GROUP_WITH: return "gim";
			case PRIVATECHAT: case PRIVATECHATOUT: case MODPRIVATECHAT: case LOGINLOGOUTNOTIFICATION: return "private";
			case TRADEREQ: case TRADE: case CHALREQ_TRADE: return "trade";
			default: return GROUP_CHAT.contains(t) ? "clan" : "game";
		}
	}

	/** The defaults, until the site says (a public live stream's; a recording's: all but private messages). */
	static final Set<String> LIVE_DEFAULT = Set.of("public", "trade", "game");
	static final Set<String> REC_DEFAULT = Set.of("public", "clan", "friends", "gim", "trade", "game");
	/** The chat kinds shown on a live stream and in a recording, from the site (/api/reel/config `chat`). */
	volatile Set<String> liveKinds = LIVE_DEFAULT;
	volatile Set<String> recKinds = REC_DEFAULT;

	/** World Hider installed (RuneLite's plugin list names it) and switched on, read from the settings now. */
	static boolean hiderOn(java.util.function.BinaryOperator<String> get) {
		return !"false".equals(get.apply("runelite", "worldhiderplugin")) && ("," + get.apply("runelite", "externalPlugins") + ",").replace(" ", "").contains(",world-hider,");
	}

	/** hw: World Hider on; brb: hidden (the streamer's hotkey or LIVE box), unhidden at hidAt. */
	static boolean hw;
	/** World Hider's Hide List on (with hw): the world switcher's rows go not at all. */
	static boolean hideRows;
	/** Walking the world switcher's list (its scrolling layer) while World Hider is on: each row masked whole. */
	static boolean rows;
	volatile boolean brb;
	long hidAt;

	/** Hide or show: what was gathered so far goes (the first tick shown holds only what came after). */
	synchronized void brb(boolean b) { brb = b; hidAt = System.currentTimeMillis(); fresh(); walked = false; fl = Map.of(); lastIx = null; subAt = -1; lastMv = null; xp = null; xa = null; last.clear(); }

	/** Why a live stream is paused (pz): logged out (the login screen, a lost connection) or hopping worlds. */
	static final int PAUSE_OUT = 1, PAUSE_HOP = 2;
	/** Paused since the last pause tick: the first tick back carries the whole HUD (as after Be right back). */
	boolean paused;

	/**
	 * A live stream's pause tick (logged out or hopping): nothing of the game or the account, only the marker (brb 1,
	 * pz why) on the last tick's place and the people in it, so viewers keep the last picture under the card. Never
	 * the login screen: no tick reads the client while logged out.
	 */
	synchronized void pause(long now, int why) {
		if (!paused) {
			paused = true;
			fresh(); walked = false; fl = Map.of(); lastIx = null; subAt = -1; lastMv = null; xp = null; xa = null;
		}
		last.clear();
		var f = frames.peekLast();
		frames.add(new Object[]{now, f == null ? 0 : f[1], f == null ? L() : f[2], L(), L(), Map.of("brb", 1, "pz", why), f == null || f.length < 7 ? 0 : f[6]});
		while (now - (long) frames.peekFirst()[0] > KEEP_MS) into(base, frames.pollFirst());
	}

	/** Hidden now or in the last minute: no OBS clip (its video would show it). */
	boolean hid() { return brb || System.currentTimeMillis() - hidAt < KEEP_MS; }

	/** The scrollbar's arrows (up) and dragger sprites, both looks. */
	static final Set<Integer> SCROLL_UP = Set.of(773, 1185), SCROLL_THUMB = Set.of(789, 790, 791, 1187, 1188, 1190);

	/**
	 * World Hider on: the world switcher's list as if scrolled to the top (its scroll offset 0, the scrollbar's dragger just
	 * under its up arrow), so where it was scrolled (the client opens it at the current world) says nothing.
	 */
	@SuppressWarnings("unchecked")
	static void pinSwitcher(Map<String, Object> u) {
		var sl = (List<int[]>) u.get("sl");
		if (sl != null) for (int i = 0; i < sl.size(); i++) if (sl.get(i)[0] >>> 16 == 69) { var e = sl.get(i).clone(); e[6] = 0; sl.set(i, e); }
		var l = (List<Object>) u.get("w69");
		if (l == null) return;
		for (var o : l) {
			if (!(o instanceof int[]) || ((int[]) o)[0] != 0 || !SCROLL_UP.contains(((int[]) o)[5])) continue;
			var up = (int[]) o;
			int top = Integer.MAX_VALUE;
			for (var q : l) if (q instanceof int[] && ((int[]) q)[0] == 0 && SCROLL_THUMB.contains(((int[]) q)[5]) && ((int[]) q)[1] == up[1]) top = Math.min(top, ((int[]) q)[2]);
			int d = up[2] + up[4] - top;
			if (top != Integer.MAX_VALUE && d != 0) for (var q : l) if (q instanceof int[] && ((int[]) q)[0] == 0 && SCROLL_THUMB.contains(((int[]) q)[5]) && ((int[]) q)[1] == up[1]) ((int[]) q)[2] += d;
		}
	}

	/** In the world switcher (69) while World Hider is on: a bare world number in a row ("302", 301 to 699) as XXX too, whatever its own settings left. */
	static String hideList(String s) { return hw && s != null ? BARE_WORLD.matcher(hide(s)).replaceAll("XXX") : hide(s); }

	static final java.util.regex.Pattern BARE_WORLD = java.util.regex.Pattern.compile("(?<![\\d,.])\\b[3-6]\\d{2}\\b(?![\\d,.])");

	/** Every recorded string: a world number ("World 302", a clan list's "W302") while World Hider is on: XXX. */
	static String hide(String s) { return hw && s != null ? WORLD.matcher(s).replaceAll("$1XXX") : s; }

	/** Everything the client draws as interface, as it stands: each open interface ("w" + group) and what it shows, where on the canvas. */
	static Map<String, Object> ui(Client c, Map<String, Object> was) {
		var u = new LinkedHashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		var roots = c.getWidgetRoots();
		if (roots != null) for (var w : roots) walk(w, u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		if (hw) pinSwitcher(u);
		// The order the client draws them in.
		u.put("wo", u.keySet().stream().filter(k -> k.startsWith("w")).map(k -> Integer.parseInt(k.substring(1))).toArray());
		// An interface that closed since: an empty list (every one ever open, so the tick taking a frame's walk sees each close). The PIN: only whether it is open.
		for (var k : was.keySet()) if (k.startsWith("w") && !u.containsKey(k)) u.put(k, List.of());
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
		// Nor private messages (163, split). The world switcher (69) is recorded as it shows: World Hider masks its rows itself
		// (as its settings say), and while it is on every "World 302" or "Current world - 302" in any text goes as XXX (hide).
		// The chatbox lines (0xa20039) too: chat goes only as its own list, private messages taken out.
		// Nothing typed is ever recorded: not the input line (a replay draws it empty), and not the chatbox prompt layer at all
		// (its prompt, the text or name being typed, and the recent private-message names it lists), whatever it is asking for.
		if (g == 213 || g == 163 || w.getId() == 0xa20039 || w.getId() == InterfaceID.Chatbox.INPUT || w.getId() == InterfaceID.Chatbox.MES_LAYER) return;
		var l = (List<Object>) u.computeIfAbsent("w" + g, k -> L());
		var p = w.getCanvasLocation();
		int x = p.getX(), y = p.getY(), t = w.getType(), wd = w.getWidth(), h = w.getHeight();
		// The client gives a part its canvas place as it draws it, so one a script made since the last frame (a spell's tooltip,
		// remade each client cycle while hovered) has none yet: where its parent puts it, as the client is about to draw it.
		if (x == -1 && w.getIndex() >= 0 && px >= 0) { x = px + w.getRelativeX(); y = py + w.getRelativeY(); }
		int[] k = t0 > y || b0 < y + h || l0 > x || r0 < x + wd ? new int[]{t0, b0, l0, r0} : new int[0];
		// A row of the world switcher's list while World Hider is on: fail closed, whatever World Hider's own settings did to it.
		// Each text as XXX (number, activity, player count alike), no sprite (flag, star, the current world's highlight) or box;
		// with its Hide List on, nothing of the rows at all. The frame, title, tabs, headers and scrollbar sit outside the list.
		if (rows) {
			if (!hideRows && t == 4 && !w.getText().isEmpty() && x != -1 && !(t0 >= y + h || b0 <= y || l0 >= x + wd || r0 <= x)) {
				var o = new ArrayList<Object>(List.of(1, x, y, wd, h, w.getFontId(), w.getTextColor() | w.getOpacity() << 24, w.getXTextAlignment(), w.getYTextAlignment(), w.getTextShadowed() ? 1 : 0, "XXX"));
				for (int v : k) o.add(v);
				l.add(o);
			}
		}
		// Not drawn this frame (a closed side tab), or a mask the client cuts the minimap and compass with.
		else if (x == -1 && y == -1) {}
		// What the client draws itself there (the minimap, the compass): where, and what it is.
		else if (w.getContentType() != 0) {
			l.add(new int[]{4, x, y, wd, h, w.getContentType(), w.getSpriteId()});
			// Text the client writes in such a part (the logout tab's "World Switcher" and "Click here to logout"): a text part on the same box.
			if (t == 4 && !w.getText().isEmpty() && !(t0 >= y + h || b0 <= y || l0 >= x + wd || r0 <= x)) {
				var o = new ArrayList<Object>(List.of(1, x, y, wd, h, w.getFontId(), w.getTextColor() | w.getOpacity() << 24, w.getXTextAlignment(), w.getYTextAlignment(), w.getTextShadowed() ? 1 : 0, hide(w.getText())));
				for (int v : k) o.add(v);
				l.add(o);
			}
		}
		else if (t0 >= y + h || b0 <= y || l0 >= x + wd || r0 <= x) {}
		// Items: when the client writes their quantity, then the clip; last their opacity when it isn't 0 (the collection
		// log fades the items not obtained, the client draws the icon at it), an additive element a site without it never reads.
		else if (w.getItemId() > 0 && t != 6) l.add(cat(cat(new int[]{2, x, y, w.getItemId(), w.getItemQuantity(), w.getItemQuantityMode()}, k), w.getOpacity() != 0 ? new int[]{w.getOpacity() & 0xff} : new int[0]));
		// Sprites carry flags: 1 tiled, 2 mirrored across, 4 upside down.
		// Below -1: RuneLite's own sprites (Bank Tags' tabs, -201 to -205).
		else if (t == 5 && w.getSpriteId() != -1) l.add(cat(new int[]{0, x, y, wd, h, w.getSpriteId(), w.getOpacity(), (w.getSpriteTiling() ? 1 : 0) | (w.isFlippedHorizontally() ? 2 : 0) | (w.isFlippedVertically() ? 4 : 0)}, k));
		else if (t == 4 && !w.getText().isEmpty()) {
			var o = new ArrayList<Object>(List.of(1, x, y, wd, h, w.getFontId(), w.getTextColor() | w.getOpacity() << 24, w.getXTextAlignment(), w.getYTextAlignment(), w.getTextShadowed() ? 1 : 0, g == 69 ? hideList(w.getText()) : hide(w.getText())));
			for (int v : k) o.add(v);
			l.add(o);
		}
		// A model (chatheads in dialogue; an item's, 4, in a dialogue's item); type 5 is a player's, left out.
		else if (t == 6 && (w.getItemId() > 0 || w.getModelType() % 5 > 0)) l.add(new int[]{5, x, y, wd, h, w.getItemId() > 0 ? 4 : w.getModelType(), w.getItemId() > 0 ? w.getItemId() : w.getModelId(), w.getAnimationId(), w.getRotationX(), w.getRotationY(), w.getRotationZ(), w.getModelZoom()});
		else if (t == 3) l.add(new int[]{3, x, y, wd, h, w.getTextColor(), w.getOpacity(), w.isFilled() ? 1 : 0});
		boolean c = t == 0 && y != -1;
		var sl = (List<int[]>) u.get("sl");
		if (c && w.getScrollHeight() > h && sl.size() < 16) sl.add(new int[]{w.getId(), x, y, wd, h, w.getScrollX(), w.getScrollY()});
		boolean was = rows;
		if (hw && g == 69 && c && w.getScrollHeight() > h) rows = true;
		try {
		for (var ks : new Widget[][]{w.getStaticChildren(), w.getDynamicChildren(), w.getNestedChildren()})
			if (ks != null) for (var ch : ks) {
				// Another interface drawn inside this one: [6, its group] where the client draws it, between this one's parts.
				if (ch != null && ch.getId() >>> 16 != g) l.add(new int[]{6, ch.getId() >>> 16});
				walk(ch, u, c ? Math.max(t0, y) : t0, c ? Math.min(b0, y + h) : b0, c ? Math.max(l0, x) : l0, c ? Math.min(r0, x + wd) : r0, x - w.getScrollX(), y - w.getScrollY());
			}
		} finally {
			rows = was;
		}
	}

	/** A plugin sprite's PNG may be at most this big (the maps are about 512 x 334), and the PNGs kept a recording this many bytes. */
	static final int PSPRITE_W = 800, PSPRITE_H = 600, PSPRITE_PNG = 512 << 10, PSPRITE_BUDGET = 4 << 20, PSPRITE_MAX = 64;
	int psb;

	/**
	 * Of the interface {@code u} (a walk), RuneLite's own sprites it shows (sprite parts with ids below -1) that {@code ov} holds:
	 * "id" -> {"$img": hash}, at most {@link #PSPRITE_MAX}. Each image is hashed once (by the SpritePixels it is) and its PNG kept
	 * in {@link #ims} while within the limits; one past them still goes by hash (the site asks, nobody sends, nothing is drawn).
	 */
	@SuppressWarnings("unchecked")
	TreeMap<String, Object> pluginSprites(Map<String, Object> u, Map<Integer, SpritePixels> ov) {
		var out = new TreeMap<String, Object>();
		if (ov == null || ov.isEmpty()) return out;
		for (var e : u.entrySet()) {
			if (!e.getKey().startsWith("w") || !(e.getValue() instanceof List)) continue;
			for (var o : (List<Object>) e.getValue()) {
				if (!(o instanceof int[]) || ((int[]) o)[0] != 0 || ((int[]) o).length < 6 || ((int[]) o)[5] >= -1) continue;
				int id = ((int[]) o)[5];
				if (out.containsKey("" + id) || out.size() >= PSPRITE_MAX) continue;
				var sp = ov.get(id);
				if (sp == null || sp.getWidth() < 1 || sp.getHeight() < 1 || sp.getPixels() == null) continue;
				var h = ih.computeIfAbsent(sp, k -> {
					int w = sp.getWidth(), ht = sp.getHeight();
					var raw = sp.getPixels();
					// The client's sprite pixels are RGB, 0 transparent: as ARGB, what the PNG holds and the site hashes.
					var px = new int[w * ht];
					for (int i = 0; i < px.length && i < raw.length; i++) px[i] = raw[i] == 0 ? 0 : raw[i] | 0xff000000;
					var hash = TapeWriter.imageHash(w, ht, px);
					if (!ims.containsKey(hash) && w <= PSPRITE_W && ht <= PSPRITE_H && psb < PSPRITE_BUDGET) try {
						var copy = new java.awt.image.BufferedImage(w, ht, java.awt.image.BufferedImage.TYPE_INT_ARGB);
						copy.setRGB(0, 0, w, ht, px, 0, w);
						var b = new ByteArrayOutputStream();
						if (javax.imageio.ImageIO.write(copy, "png", b) && b.size() <= PSPRITE_PNG) { ims.put(hash, b.toByteArray()); psb += b.size(); }
					} catch (IOException x) {}
					return hash;
				});
				out.put("" + id, Map.of("$img", h));
			}
		}
		return out;
	}

	static boolean pin(Client c) { var w = c.getWidget(213, 0); return w != null && !w.isHidden(); }

	static int[] cat(int[] a, int[] b) { return b.length == 0 ? a : IntStream.concat(Arrays.stream(a), Arrays.stream(b)).toArray(); }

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
	synchronized void loaded() { poh.clear(); locs.clear(); items.clear(); anims.clear(); dr.clear(); live = false; rlc = null; vars.clear(); vars.addAll(BASE_VARS); }

	/** live: the map has loaded (logged in); objects that come or go from then on are the scene changing, not loading. */
	volatile boolean live;
	/** Objects the map loaded that went since (ToB's Nylocas pillars, chest-room covers): [id, x, y, plane, config]... */
	final List<int[]> dr = new ArrayList<>();

	/** The Player-owned House plugin's objects (PohPlugin.pohObjects): those with a minimap icon, as they came and went. */
	final Map<TileObject, net.runelite.client.plugins.poh.PohIcons> poh = new HashMap<>();
	/** Each POH icon's picture hash (its PNG in ims once, within the plugin sprites' budget). */
	final Map<net.runelite.client.plugins.poh.PohIcons, String> pohImg = new EnumMap<>(net.runelite.client.plugins.poh.PohIcons.class);

	/** A game or wall decoration object came (add) or went: kept when the POH plugin has an icon for it, as the plugin keeps it. */
	synchronized void poh(TileObject o, boolean add) {
		var i = add ? net.runelite.client.plugins.poh.PohIcons.getIcon(o.getId()) : null;
		if (i == null) poh.remove(o);
		else if (poh.size() < 200) poh.put(o, i);
	}

	/** The icon switch (PohConfig) each POH icon is shown by, as PohOverlay.updateConfig reads them. */
	static String pohSwitch(net.runelite.client.plugins.poh.PohIcons i) {
		switch (i) {
			case ALTAR: return "showAltar";
			case GLORY: return "showGlory";
			case REPAIR: return "showRepairStand";
			case POOLS: return "showPools";
			case EXITPORTAL: return "showExitPortal";
			case SPELLBOOKALTAR: return "showSpellbook";
			case JEWELLERYBOX: return "showJewelleryBox";
			case MAGICTRAVEL: return "showMagicTravel";
			case PORTALNEXUS: return "showPortalNexus";
			case DIGSITEPENDANT: return "showDigsitePendant";
			case XERICSTALISMAN: return "showXericsTalisman";
			case MYTHICALCAPE: return "showMythicalCape";
			default: return "showPortals";
		}
	}

	/**
	 * What the POH plugin's overlay draws on the minimap this tick (PohOverlay.render): each icon shown of the objects on our plane
	 * within 2350 (local units) of us, as [x, y (world, 1/128 tile: the object's local location), {"$img": hash}, ...]. Empty when
	 * the plugin is off or there are none.
	 */
	List<Object> pohIcons(Map<String, String> rl, WorldView wv, Player me) {
		var out = new ArrayList<Object>();
		if (!rl.containsKey("poh") || poh.isEmpty()) return out;
		var at = me.getLocalLocation();
		for (var e : poh.entrySet()) {
			var o = e.getKey();
			var lp = o.getLocalLocation();
			if (o.getPlane() != wv.getPlane() || lp == null || at.distanceTo(lp) > 2350 || "false".equals(rl.get("poh." + pohSwitch(e.getValue())))) continue;
			var h = pohImg.computeIfAbsent(e.getValue(), i -> imagePng(i.getImage()));
			if (h == null) continue;
			out.add((wv.getBaseX() << 7) + lp.getX());
			out.add((wv.getBaseY() << 7) + lp.getY());
			out.add(Map.of("$img", h));
		}
		return out;
	}

	/** A plugin's picture, hashed as the other plugin sprites; its PNG kept within their budget. Null when it can't be read. */
	String imagePng(java.awt.image.BufferedImage im) {
		if (im == null || im.getWidth() < 1 || im.getHeight() < 1 || im.getWidth() > 64 || im.getHeight() > 64) return null;
		int w = im.getWidth(), ht = im.getHeight();
		var px = im.getRGB(0, 0, w, ht, null, 0, w);
		var hash = TapeWriter.imageHash(w, ht, px);
		if (!ims.containsKey(hash) && psb < PSPRITE_BUDGET) try {
			var copy = new java.awt.image.BufferedImage(w, ht, java.awt.image.BufferedImage.TYPE_INT_ARGB);
			copy.setRGB(0, 0, w, ht, px, 0, w);
			var b = new ByteArrayOutputStream();
			if (javax.imageio.ImageIO.write(copy, "png", b)) { ims.put(hash, b.toByteArray()); psb += b.size(); }
		} catch (IOException x) {}
		return hash;
	}

	/** An object went: one that came during play leaves dl; one the map loaded joins dr. */
	synchronized void gone(TileObject o, int config) {
		var w = o.getWorldLocation();
		anims.remove(o);
		if (locs.remove(o) == null && live && dr.size() < 500) dr.add(new int[]{o.getId(), w.getX(), w.getY(), w.getPlane(), config});
	}

	/** An object (scenery, wall, floor decoration) came while logged in, after the map loaded; config -1: it went. */
	synchronized void loc(TileObject o, int config) {
		var w = o.getWorldLocation();
		if (config < 0) { locs.remove(o); anims.remove(o); }
		// One the map loaded coming back as it was (a door shut again): the map's own once more, out of dr, not into dl.
		else if (live && dr.removeIf(e -> e[0] == o.getId() && e[1] == w.getX() && e[2] == w.getY() && e[3] == w.getPlane() && e[4] == config)) {}
		else if (live && locs.size() < 500) locs.put(o, new int[]{o.getId(), w.getX(), w.getY(), w.getPlane(), config});
	}

	synchronized void item(TileItem i, WorldPoint w, boolean add) {
		if (!add) items.remove(i);
		else if (items.size() < 500) items.put(i, new int[]{i.getId(), i.getQuantity(), w.getX(), w.getY(), w.getPlane(), i.getDespawnTime(), i.getVisibleTime(), i.isPrivate() ? 1 : 0, i.getOwnership()});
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
		// to use and the one dragged ([x, y, item] on the canvas), the mouse button held,
		// then its sub-menus when it has any (subMenu). ix [[ms, [menu or 0, entries, texts, selected or 0, dragged or 0, button(, sub)]]] when it changed.
		var e = c.getMenuEntries();
		boolean open = c.isMenuOpen();
		List<String> t = L();
		for (int i = e.length; i-- > 0 && (open || t.isEmpty()); ) Collections.addAll(t, hide(e[i].getOption()), hide(e[i].getTarget()));
		var x = new Object[]{open ? new int[]{c.getMenuX(), c.getMenuY()} : 0, e.length, t, at(c.isWidgetSelected() ? c.getSelectedWidget() : null), at(c.isDraggingWidget() ? c.getDraggedWidget() : null), c.getMouseCurrentButton()};
		var sm = open ? subMenu(c, e, m.getX(), m.getY()) : null;
		if (!open) subAt = -1;
		if (sm != null) { x = Arrays.copyOf(x, 7); x[6] = sm; }
		var mc = !Arrays.deepEquals(x, lastIx);
		if (mc && ix.size() < 60) ix.add(new Object[]{s[8], lastIx = x});
		// The interface again, as it changed on this frame (the client answers a click, a key or the wheel on the next frame, not the next tick).
		// wf [[ms, {key: what changed}]]:
		// wo whole, sl and an interface "w" + group as [kept from the start, kept from the end, the parts between].
		// Walked only when it could have changed: the mouse (or camera) moved or clicked, or the last walk found a change (it goes on
		// changing: a scroll, the client laying a new part out a frame later); else every 100 ms (the wheel, keys, timers, typing).
		// At most every 50 ms while things move (100 ms when nothing does), at once on a click or a menu or drag change.
		int y = mv.size() << 8 | clicks.size();
		if (!mc && (y & 255) == (wk & 255) && now - wAt < (wch || y != wk ? 50 : 100)) return;
		wk = y;
		wAt = now;
		walked = true;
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

	/**
	 * The open menu's sub-menus (an entry like "Teleport" that opens a second box beside it), only when it has any:
	 * [menu width, [rows with one, top first], the one showing or 0]; showing: [its row, x, y, width, height,
	 * [option, target, ...] top first], the client's own box. Texts hidden as the menu's are.
	 */
	Object[] subMenu(Client c, MenuEntry[] e, int mx, int my) {
		int n = e.length, x0 = c.getMenuX(), y0 = c.getMenuY(), w0 = c.getMenuWidth(), h0 = c.getMenuHeight();
		var subs = new Menu[n];
		var rows = new ArrayList<Integer>();
		for (int r = 0; r < n; r++) if ((subs[r] = e[n - 1 - r].getSubMenu()) != null) rows.add(r);
		if (rows.isEmpty()) return null;
		var box = new int[n][];
		for (int r : rows) box[r] = new int[]{subs[r].getMenuX(), subs[r].getMenuY(), subs[r].getMenuWidth(), subs[r].getMenuHeight()};
		int r = subAt = subOpen(subAt, mx, my, x0, y0, w0, h0, box);
		Object open = 0;
		if (r >= 0) {
			List<String> t = L();
			var se = subs[r].getMenuEntries();
			for (int i = se.length; i-- > 0; ) Collections.addAll(t, hide(se[i].getOption()), hide(se[i].getTarget()));
			open = new Object[]{r, box[r][0], box[r][1], box[r][2], box[r][3], t};
		}
		return new Object[]{w0, rows.stream().mapToInt(i -> i).toArray(), open};
	}

	/**
	 * Which row's sub-menu shows (-1 none), the menu's rows top first, each sub-menu's [x, y, w, h] or null: the client
	 * opens one with the mouse over its row and keeps it there while the mouse is off the menu's rows (in the sub-menu,
	 * on the title); another row closes it.
	 */
	static int subOpen(int was, int mx, int my, int x0, int y0, int w0, int h0, int[][] box) {
		int n = box.length, top = y0 + h0 - 3 - n * ROW;
		if (mx >= x0 && mx < x0 + w0 && my >= top && my < top + n * ROW) return box[(my - top) / ROW] != null ? (my - top) / ROW : -1;
		return was >= 0 && was < n && box[was] != null ? was : -1;
	}

	/** A menu row's height. */
	static final int ROW = 15;
	/** The row whose sub-menu showed on the last frame, -1 none. */
	int subAt = -1;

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

	synchronized void hit(Actor a, Hitsplat h, Player me, int gc) { if (hits.size() < 256) hits.add(new Object[]{key(a, me), h.getAmount(), h.getHitsplatType(), gc, h.getDisappearsOnGameCycle()}); }

	/** A sound played: x and y -1 unless it is an area sound. */
	synchronized void snd(int id, int delay, int x, int y, int range) { snd(id, delay, x, y, range, false); }

	/**
	 * A sound played; `muted`: a plugin consumed it, so the player didn't hear it (RuneLite's Music plugin mutes: area sounds of
	 * their own, others', NPCs', the world's, prayer sounds). Those carry a 7th element, 1; heard ones stay six long.
	 */
	synchronized void snd(int id, int delay, int x, int y, int range, boolean muted) {
		if (snd.size() < 64) snd.add(muted ? new int[]{id, delay, 0, x, y, range, 1} : new int[]{id, delay, 0, x, y, range});
	}

	/** RuneLite reports a projectile on every frame it moves: kept once, where it starts and where it lands. */
	synchronized void shot(Projectile p, Player me) {
		if (!seen.add(p) || shots.size() >= 256) return;
		var f = p.getSourcePoint();
		var t = p.getTargetPoint();
		shots.add(new Object[]{p.getId(), key(p.getSourceActor(), me), key(p.getTargetActor(), me), f == null ? 0 : f.getX(), f == null ? 0 : f.getY(),
			t == null ? 0 : t.getX(), t == null ? 0 : t.getY(), p.getEndCycle() - p.getStartCycle(), p.getStartCycle(), p.getEndCycle(), p.getSlope(), p.getStartHeight(), p.getEndHeight(), p.getStartPos()});
	}

	/** A tick's events start again (the lists the last went up in stay with it). */
	void fresh() {
		hits = L(); shots = L(); chat = L(); clicks = L(); mv = L(); cp = L();
		gfx = L(); af = L(); wf = L(); ix = L(); snd = L(); ph = L(); ad = L();
		afMs = -99;
		wk = 0;
	}

	synchronized void clear() {
		xa = null;
		ichAt = null;
		paused = false;
		frames.clear(); looks.clear(); refs.clear(); last.clear(); base.clear(); near.clear(); anims.clear(); seenAt.clear(); phases.clear();
		grpIn = null;
		// Nothing of the client's held once off: the actors of the last tick go with it.
		self = null; nx = null;
		fresh();
		xp = null;
		lastMv = null;
		// The info box images' budget is a recording's: it starts again with the tape.
		ims.clear();
		ih.clear();
		pohImg.clear();
		ci.clear();
		ciAt.clear();
		toDraw.clear();
		priced.clear();
		imb = 0;
		psb = 0;
		tickAt = 0;
	}

	/** The frames from {@code from} to {@code to} (epoch ms) and the looks of who is in them, gzipped JSON; null when none.
	 * With {@code full} the first frame carries our whole HUD as it stood then (a live stream's batches only every 30 s). */
	byte[] cut(long from, long to, Gson gson, boolean full) throws IOException { return cut(from, to, gson, full, recKinds); }

	/** kinds: the chat kinds this cut shows (a live stream's or a recording's); every other line is left out. */
	byte[] cut(long from, long to, Gson gson, boolean full, Set<String> kinds) throws IOException {
		var fs = new ArrayList<Object[]>();
		var lk = new HashMap<String, int[]>();
		// Under the lock only copies of the lists (a frame is never changed once kept; looks is concurrent, and keeps every look the tape shows); the rest, JSON and gzip outside it.
		Object[][] all;
		Map st;
		synchronized (this) { all = frames.toArray(new Object[0][]); st = new HashMap<>(base); }
		for (var f : all) if ((long) f[0] < from) into(st, f);
		else if ((long) f[0] <= to) {
			if (fs.isEmpty() && full) {
				for (var k : "xp chat cp click mv gfx af snd wf ix la ph pz ad".split(" ")) st.remove(k);
				into(st, f);
				f = Arrays.copyOf(f, Math.max(6, f.length));
				f[5] = st;
			}
			// Lines the chat box never showed (Chat Filter removed them), and the kinds switched off here; cp goes by its line's kind.
			for (var k : List.of("chat", "cp")) if (f.length > 5 && f[5] instanceof Map && ((Map) f[5]).containsKey(k) && ((List<Object[]>) ((Map) f[5]).get(k)).stream().anyMatch(x -> x[2] == null || !kinds.contains(lineKinds.getOrDefault(x, "game")))) {
				var m = new HashMap<>((Map<String, Object>) f[5]);
				var ch = new ArrayList<>((List<Object[]>) m.get(k));
				ch.removeIf(x -> x[2] == null || !kinds.contains(lineKinds.getOrDefault(x, "game")));
				if (ch.isEmpty()) m.remove(k);
				else m.put(k, ch);
				f = f.clone();
				f[5] = m;
			}
			fs.add(f);
			for (var a : (List<Object[]>) f[2]) { var r = (String) ref(a); if (looks.containsKey(r)) lk.put(r, looks.get(r)); }
		}
		if (fs.isEmpty()) return null;
		for (int lean = 0; ; lean++) {
			var w = new TapeWriter();
			for (var f : fs) w.add(f);
			var gz = w.gzip(gson, lk);
			// Over what the site takes (a crowd moving): sent again without the others between ticks.
			if (gz.length < 500_000 || lean > 0) return gz;
			fs.replaceAll(f -> { if (!(f.length > 5 && f[5] instanceof Map)) return f; var m = new HashMap<>((Map<String, Object>) f[5]); m.keySet().removeAll(List.of("af", "wf")); f = f.clone(); f[5] = m; return f; });
		}
	}
}
