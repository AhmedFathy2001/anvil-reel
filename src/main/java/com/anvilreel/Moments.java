package com.anvilreel;

import static com.anvilreel.Util.*;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;
import net.runelite.api.WorldType;
import net.runelite.api.gameval.ItemID;

/**
 * What happened, from the game's own chat lines (and a raid chest's contents): one raw event per
 * occurrence, the shape POST /api/plugin/event takes (kind, ids, amounts, when). Signed in, the site
 * decides what each one means; not signed in, {@link #clipLocally} does. RuneLite-free, so every line
 * is unit-tested.
 *
 * A kill's count line and its time line arrive a moment apart, in either order: the kill waits up to
 * {@link #PAIR_MS} for its time (see {@link #flush}), and a pet or drop right after a kill names it.
 */
class Moments {
	static final long PAIR_MS = 1_500, NAMES_MS = 6_000, CAUSE_MS = 10_000, WIPE_MS = 12_000, PK_MS = 6_000, KEY_MS = 10_000;

	static final Pattern KC = Pattern.compile("^Your (?:completed |subdued )?(?<name>.+?) (?:kill |completion |success |chest )?count is: (?<n>[\\d,]+)"),
		TIME = Pattern.compile("(?<!\\d)(?:(\\d{1,2}):)?(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,2}))?"),
		DURATION = Pattern.compile("(?i)(?:total completion time|raid is complete!.*duration|duration):\\s*"),
		SUBTIME = Pattern.compile("(?i)challenge complete:|challenge time:|challenge completion time|wave \\d+ completed|delve level"),
		COX_ROOM = Pattern.compile("^(?:Combat|Puzzle) room '?(?<room>.+?)'? complete! Duration: "),
		TOB_ROOM = Pattern.compile("^Wave '(?<room>.+?)' \\((?<mode>Entry|Normal|Hard) Mode\\) complete!\\s*Duration: "),
		TOA_ROOM = Pattern.compile("^Challenge complete: (?<room>.+?)\\. Duration: "),
		PET = Pattern.compile("^You have a funny feeling like you're being followed|^You feel something weird sneaking into your backpack"),
		CLOG = Pattern.compile("^New item added to your collection log: (?<item>.+?)\\.?$"),
		DROP = Pattern.compile("^(?:Valuable|Untradeable) drop: (?:(?<qty>[\\d,]+) x )?(?<item>.+?)(?: \\((?<gp>[\\d,]+) coins\\))?\\.?$"),
		CA = Pattern.compile("^Congratulations, you've completed an? (?<tier>\\w+) combat task: (?<task>.+?)\\.?(?: \\(\\d+ points?\\)\\.?)?$"),
		LEVEL = Pattern.compile("you(?:'ve|’ve)? just advanced (?:your|an?) (?<skill>\\w+) level\\. You are now level (?<level>\\d+)"),
		WIPE = Pattern.compile("(?i)^your party (?:has )?(?:failed|been wiped|has fallen)|^your party has all died"),
		// The game's broadcast (clan, GIM): "Name has opened a loot key worth 245,003 coins!" (the number can come blank).
		LOOT_KEY = Pattern.compile("^(?<who>.+?) has opened a loot key worth (?<gp>[\\d,]+)? *coins!?$");

	/** World types whose fights are never a PK, wherever they are. */
	static final Set<WorldType> SAFE_WORLDS = EnumSet.of(WorldType.DEADMAN, WorldType.PVP_ARENA, WorldType.LAST_MAN_STANDING);
	/** Castle Wars' arena, above and below ground (its lobby on a PvP world is real PvP). */
	static final Set<Integer> SAFE_REGIONS = Set.of(9520, 9620);

	/** The raid a completion count names. */
	static final Map<String, String> RAIDS = Map.of("chambers of xeric", "cox", "theatre of blood", "tob", "tombs of amascut", "toa");

	/** The uniques ("purples") each raid's chest can hold. */
	static final Set<Integer> PURPLES = Set.of(ItemID.DRAGON_CLAWS, ItemID.TWISTED_BOW, ItemID.TWISTED_BUCKLER, ItemID.ELDER_MAUL, ItemID.DRAGONHUNTER_XBOW,
		ItemID.DINHS_BULWARK, ItemID.ANCESTRAL_HAT, ItemID.ANCESTRAL_ROBE_TOP, ItemID.ANCESTRAL_ROBE_BOTTOM, ItemID.KODAI_INSIGNIA, ItemID.RAIDS_PRAYERSCROLL,
		ItemID.RAIDS_PRAYERSCROLL_AUGURY, 22477, ItemID.GHRAZI_RAPIER, ItemID.SANGUINESTI_STAFF_UNCHARGED, ItemID.JUSTICIAR_FACEGUARD, ItemID.JUSTICIAR_CHESTGUARD,
		ItemID.JUSTICIAR_LEG_GUARDS, ItemID.SCYTHE_OF_VITUR_UNCHARGED, ItemID.OSMUMTENS_FANG, ItemID.LIGHTBEARER, ItemID.ELIDINIS_WARD, ItemID.MASORI_MASK,
		ItemID.MASORI_BODY, ItemID.MASORI_CHAPS, ItemID.TUMEKENS_SHADOW_UNCHARGED);

	final List<JsonObject> out = new ArrayList<>();
	/** The kill whose count or time came first: {npc, kc, timeMs, pb, at}. */
	JsonObject pending;
	long pendingAt;
	String lastNpc;
	long lastKc, lastKillAt;
	String attacker;
	long attackedAt, hitAt, deathAt;
	String deathRaid;
	boolean wipeSent;
	long chestAt = Long.MIN_VALUE / 2, keyAt = Long.MIN_VALUE / 2;
	/** Players we hit lately (lower case) and when: one dying soon after is our kill. */
	final Map<String, Long> hitPlayers = new HashMap<>();
	int seq;

	/** A chat line (tags already removed). The events it completes come out of {@link #flush}. */
	synchronized void chat(String line, String raid, long now) {
		if (line == null) return;
		Matcher m;
		if ((m = COX_ROOM.matcher(line)).find() || (m = TOB_ROOM.matcher(line)).find() || (m = TOA_ROOM.matcher(line)).find()) {
			var t = TIME.matcher(line);
			var e = ev("raid", now, "room", m.group("room"), "stage", "room", "raid", raid);
			if (t.find(m.end())) e.addProperty("timeMs", ms(t));
			out.add(e);
			return;
		}
		if ((m = KC.matcher(line)).find()) {
			var p = open(now);
			p.addProperty("npc", m.group("name"));
			p.addProperty("kc", Long.parseLong(m.group("n").replace(",", "")));
			return;
		}
		if (!SUBTIME.matcher(line).find() && (m = DURATION.matcher(line)).find()) {
			var t = TIME.matcher(line);
			if (t.find(m.end())) {
				var p = open(now);
				p.addProperty("timeMs", ms(t));
				if (line.toLowerCase(Locale.ROOT).contains("(new personal best)")) p.addProperty("pb", true);
			}
			return;
		}
		if (PET.matcher(line).find()) {
			out.add(ev("pet", now, "npc", named(now), "kc", named(now) == null ? null : lastKc));
			return;
		}
		if ((m = CLOG.matcher(line)).find()) {
			out.add(ev("clog", now, "itemName", m.group("item")));
			return;
		}
		if ((m = DROP.matcher(line)).find()) {
			out.add(ev("drop", now, "itemName", m.group("item"), "quantity", m.group("qty") == null ? 1 : Long.parseLong(m.group("qty").replace(",", "")),
				"valueGp", m.group("gp") == null ? null : Long.parseLong(m.group("gp").replace(",", "")), "npc", named(now), "raid", raid));
			return;
		}
		if ((m = CA.matcher(line)).find()) {
			out.add(ev("ca", now, "task", m.group("task"), "tier", m.group("tier")));
			return;
		}
		if ((m = LEVEL.matcher(line)).find()) {
			out.add(ev("level", now, "skill", m.group("skill"), "level", Integer.parseInt(m.group("level"))));
			return;
		}
		if (WIPE.matcher(line).find() && raid != null) wipe(raid, now);
	}

	/** A broadcast (clan, GIM or game) naming us opening a loot key, once per opening. */
	synchronized void lootKey(String line, String me, long now) {
		Matcher m;
		if (line == null || me == null || !(m = LOOT_KEY.matcher(line.replace('\u00a0', ' '))).find() || now - keyAt < KEY_MS) return;
		var who = m.group("who");
		if (!who.equalsIgnoreCase("You") && !who.equalsIgnoreCase(me.replace('\u00a0', ' '))) return;
		keyAt = now;
		out.add(ev("lootkey", now, "valueGp", m.group("gp") == null ? null : Long.parseLong(m.group("gp").replace(",", ""))));
	}

	/** We landed a hit on another player. */
	synchronized void hitPlayer(String name, long now) {
		if (empty(name)) return;
		hitPlayers.values().removeIf(t -> now - t > PK_MS);
		hitPlayers.put(name.replace('\u00a0', ' ').toLowerCase(Locale.ROOT), now);
	}

	/** Another player died: ours (a pk) when we hit them within {@link #PK_MS}, in dangerous PvP only. */
	synchronized void playerDied(String name, boolean dangerous, long now) {
		if (empty(name)) return;
		name = name.replace('\u00a0', ' ');
		var t = hitPlayers.remove(name.toLowerCase(Locale.ROOT));
		if (t != null && now - t <= PK_MS && dangerous) out.add(ev("pk", now, "victim", name));
	}

	/**
	 * Dangerous PvP, as the Anvil plugin counts a PK: the Wilderness or a PvP world. Never Deadman, PvP Arena or LMS worlds,
	 * a minigame (LMS in game, or any instance: Soul Wars, PvP Arena fights) or Castle Wars' arena.
	 */
	static boolean dangerousPvp(boolean wildy, Set<WorldType> world, boolean minigame, int region) {
		return (wildy || world.contains(WorldType.PVP)) && Collections.disjoint(world, SAFE_WORLDS) && !minigame && !SAFE_REGIONS.contains(region);
	}

	/** Something had us as its target (an NPC or a player, by name). */
	synchronized void targeted(String name, long now) {
		attacker = name;
		attackedAt = now;
	}

	/** We took damage: what had us targeted then is what killed us, if we die soon. */
	synchronized void hit(long now) { hitAt = now; }

	/** We died: what had us targeted when we last took damage (nothing: a mechanic or a fall). */
	synchronized void death(String raid, long now) {
		var cause = attacker != null && hitAt - attackedAt <= CAUSE_MS && now - hitAt <= CAUSE_MS ? attacker : null;
		out.add(ev("death", now, "cause", cause, "raid", raid));
		deathAt = now;
		deathRaid = raid;
		wipeSent = false;
	}

	/** In a raid, the party wiped (the game says so, or the plugin saw every member down). */
	synchronized void wipe(String raid, long now) {
		if (wipeSent && now - deathAt < WIPE_MS) return;
		wipeSent = true;
		out.add(ev("wipe", now, "raid", raid));
	}

	/** A raid chest's contents, once per opening: purple when it holds a unique. */
	synchronized void chest(String raid, int[] itemIds, java.util.function.IntFunction<String> name, long now) {
		if (raid == null || now - chestAt < 60_000) return;
		chestAt = now;
		Integer purple = null;
		for (int id : itemIds) if (PURPLES.contains(id)) purple = id;
		out.add(ev("chest", now, "raid", raid, "purple", purple != null, "itemId", purple, "itemName", purple == null ? null : name.apply(purple)));
	}

	/** The events finished by now: a kill after its pairing window, as a kill (or a raid completion), and a pb when it was one. */
	synchronized List<JsonObject> flush(long now) {
		if (pending != null && now - pendingAt >= PAIR_MS) {
			var p = pending;
			pending = null;
			var npc = str(p, "npc");
			if (!npc.isEmpty()) {
				var raid = RAIDS.get(npc.toLowerCase(Locale.ROOT).replaceAll(" \\(.*$|:.*$| challenge mode| hard mode| expert mode| entry mode", ""));
				var time = p.has("timeMs") ? p.get("timeMs").getAsLong() : null;
				lastNpc = npc;
				lastKc = p.get("kc").getAsLong();
				lastKillAt = pendingAt;
				out.add(raid != null ? ev("raid", pendingAt, "raid", raid, "stage", "complete", "npc", npc, "kc", lastKc, "timeMs", time)
					: ev("kill", pendingAt, "npc", npc, "kc", lastKc, "timeMs", time));
				if (bool(p, "pb") && time != null) out.add(ev("pb", pendingAt, "npc", npc, "timeMs", time, "pb", true, "raid", raid));
			}
		}
		if (out.isEmpty()) return List.of();
		var l = new ArrayList<>(out);
		out.clear();
		return l;
	}

	JsonObject open(long now) {
		if (pending == null || now - pendingAt > PAIR_MS * 2) {
			pending = new JsonObject();
			pendingAt = now;
		}
		return pending;
	}

	/** The boss just killed, for a pet or drop that follows it. */
	String named(long now) {
		if (pending != null && !str(pending, "npc").isEmpty()) return str(pending, "npc");
		return lastNpc != null && now - lastKillAt <= NAMES_MS ? lastNpc : null;
	}

	JsonObject ev(String kind, long at, Object... kv) {
		var e = obj(kv);
		e.addProperty("kind", kind);
		e.addProperty("key", kind + "|" + at + "|" + seq++);
		e.addProperty("at", Instant.ofEpochMilli(at).toString());
		return e;
	}

	/** h:mm:ss.cc or mm:ss.cc → ms. */
	static long ms(Matcher t) {
		long h = t.group(1) == null ? 0 : Long.parseLong(t.group(1)), m = Long.parseLong(t.group(2)), s = Long.parseLong(t.group(3));
		var f = t.group(4);
		long frac = f == null ? 0 : Long.parseLong(f) * (f.length() == 1 ? 100 : 10);
		return ((h * 60 + m) * 60 + s) * 1000 + frac;
	}

	// ---- Not signed in: Reel decides ----

	/** Whether the player's own Reel settings clip this event, not signed in. */
	static boolean clipLocally(JsonObject e, ReelConfig c) {
		switch (str(e, "kind")) {
			case "kill": return c.clipKills();
			case "pb": return c.clipPbs();
			case "raid": return c.clipRaids() && "complete".equals(str(e, "stage"));
			case "wipe": return c.clipRaids();
			case "chest": return c.clipRaids() && bool(e, "purple");
			case "pet":
			case "clog": return c.clipDrops();
			case "drop": return c.clipDrops() && e.has("valueGp") && e.get("valueGp").getAsLong() >= ReelConfig.minDropGp(c);
			case "lootkey": return c.clipDrops() && e.has("valueGp") && e.get("valueGp").getAsLong() >= ReelConfig.minDropGp(c);
			case "pk": return c.clipPks();
			case "death": return c.clipDeaths();
			case "level":
			case "ca": return c.clipLevels();
			default: return false;
		}
	}

	static final Map<String, String> RAID_NAMES = Map.of("cox", "the Chambers of Xeric", "tob", "the Theatre of Blood", "toa", "the Tombs of Amascut");

	/** The webhook post's line, the way the site words a clip. */
	static String caption(String rsn, JsonObject e) {
		var who = empty(rsn) ? "You" : rsn;
		var npc = str(e, "npc");
		var raid = RAID_NAMES.getOrDefault(str(e, "raid"), "");
		var time = e.has("timeMs") ? " in " + fmt(e.get("timeMs").getAsLong()) : "";
		switch (str(e, "kind")) {
			case "kill": return who + " killed " + npc + (e.has("kc") ? " (kill " + e.get("kc").getAsLong() + ")" : "");
			case "pb": return who + " set a personal best at " + npc + ": " + fmt(e.get("timeMs").getAsLong());
			case "raid": return who + ("complete".equals(str(e, "stage")) ? " completed " + raid : " cleared " + str(e, "room")) + time;
			case "wipe": return who + " wiped in " + (raid.isEmpty() ? "a raid" : raid);
			case "chest": return who + " opened a purple in " + raid + (e.has("itemName") ? ": " + str(e, "itemName") : "");
			case "pet": return who + " got a pet" + (npc.isEmpty() ? "" : " from " + npc);
			case "clog": return who + " added " + str(e, "itemName") + " to the collection log";
			case "drop": return who + " got " + str(e, "itemName") + (e.has("valueGp") ? " (" + String.format(Locale.ROOT, "%,d", e.get("valueGp").getAsLong()) + " coins)" : "") + (npc.isEmpty() ? "" : " from " + npc);
			case "lootkey": return who + " opened a loot key" + (e.has("valueGp") ? " worth " + String.format(Locale.ROOT, "%,d", e.get("valueGp").getAsLong()) + " coins" : "");
			case "pk": return who + " killed " + str(e, "victim");
			case "death": return who + " died" + (e.has("cause") ? " to " + str(e, "cause") : "") + (raid.isEmpty() ? "" : " in " + raid);
			case "level": return who + " reached " + str(e, "level") + " " + str(e, "skill");
			case "ca": return who + " completed a " + str(e, "tier") + " combat task: " + str(e, "task");
			case "clip": return who + " clipped this";
			default: return who;
		}
	}

	/** m:ss.t, or h:mm:ss.t: the way the game writes a time. */
	static String fmt(long ms) {
		long t = Math.round(ms / 100.0), s = t / 10, h = s / 3600;
		return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d.%d", h, s / 60 % 60, s % 60, t % 10) : String.format(Locale.ROOT, "%d:%02d.%d", s / 60, s % 60, t % 10);
	}
}
