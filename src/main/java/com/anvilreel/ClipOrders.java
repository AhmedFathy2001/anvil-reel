package com.anvilreel;

import com.google.gson.JsonObject;
import java.util.*;

/**
 * Signed in: the OBS clips Reel saves, by the moment's key. Reel saves its own moments the instant it
 * sees them (OBS's buffer holds the seconds before); the site's order for that key then only brings
 * the upload token, never a second save. An order for a moment Reel didn't see (a tile the site
 * decided) is saved at its saveAt, unless it's older than the expiry. A moment of Reel's the site
 * ordered nothing for is not wanted: its clip goes, when it is in Reel's folder.
 */
final class ClipOrders {
	enum Act { SAVE, UPLOAD, DROP, WAIT, BACKLOG, NONE }

	interface Post { int post(String token) throws java.io.IOException; }

	/** Up under {@code first}; a 410 (a catch-up issued a newer token meanwhile) tries once more with the newest. The last status. */
	static int send(String first, java.util.function.Supplier<String> newest, Post p) throws java.io.IOException {
		int code = p.post(first);
		if (code != 410) return code;
		var n = newest.get();
		return n != null && !n.equals(first) ? p.post(n) : code;
	}

	static final class Order {
		final String key;
		String token;
		/** The site keeps no copy (no destination): the clip stays the player's. */
		boolean keep, unwanted, unanswered;
		/** Our moment's event: a clip the site never answered for goes to the backlog with it. */
		JsonObject event;
		LocalClips.Clip clip;

		Order(String key) { this.key = key; }
	}

	final Map<String, Order> byKey = new LinkedHashMap<String, Order>() {
		@Override protected boolean removeEldestEntry(Map.Entry<String, Order> e) { return size() > 64; }
	};

	/** Our own moment, saved now: false when this key is already saved (or being saved). */
	synchronized boolean mine(String key) { return mine(key, null); }

	synchronized boolean mine(String key, JsonObject event) {
		if (key == null || byKey.containsKey(key)) return false;
		var o = new Order(key);
		o.event = event;
		byKey.put(key, o);
		return true;
	}

	/** The report of these moments failed or got no answer: their clips go to the backlog (now, or once saved). The clips to let go. */
	synchronized List<LocalClips.Clip> unanswered(Collection<String> sent) {
		var out = new ArrayList<LocalClips.Clip>();
		for (var k : sent) {
			var o = byKey.get(k);
			if (o == null || o.token != null || o.keep || o.unwanted) continue;
			o.unanswered = true;
			if (o.clip != null) out.add(o.clip);
		}
		return out;
	}

	/** Signed out with reports still queued: every unanswered one. */
	synchronized List<LocalClips.Clip> unansweredAll() { return unanswered(new ArrayList<>(byKey.keySet())); }

	synchronized JsonObject event(String key) {
		var o = byKey.get(key);
		return o == null ? null : o.event;
	}

	/**
	 * The site's order: SAVE (at its saveAt), UPLOAD (the clip is here, now with its token) or NONE
	 * (already saved and waiting, replay only, or too old to save). token: null for a replay-only order;
	 * keep: the order's token was JSON null (saved, uploaded nowhere).
	 */
	synchronized Act order(String key, String token, boolean keep, long at, long now, long expiryMs) {
		var o = byKey.get(key);
		if (o != null) {
			o.unwanted = false;
			o.unanswered = false;
			if (token != null) o.token = token;
			o.keep |= keep;
			return token != null && o.clip != null && !o.clip.uploaded ? Act.UPLOAD : Act.NONE;
		}
		if (token == null && !keep) return Act.NONE;
		if (at > 0 && now - at > expiryMs) return Act.NONE;
		o = new Order(key);
		o.token = token;
		o.keep = keep;
		byKey.put(key, o);
		return Act.SAVE;
	}

	/** The site answered our moments {@code sent}; {@code ordered} the keys it ordered. The clips of those it didn't want, to drop. */
	synchronized List<LocalClips.Clip> answered(Collection<String> sent, Set<String> ordered) {
		var out = new ArrayList<LocalClips.Clip>();
		for (var k : sent) {
			var o = byKey.get(k);
			if (o == null || ordered.contains(k) || o.token != null || o.keep) continue;
			o.unwanted = true;
			if (o.clip != null) out.add(o.clip);
			o.clip = null;
		}
		return out;
	}

	/** OBS saved {@code key}'s clip: UPLOAD (token known), DROP (not wanted), WAIT (no answer yet) or NONE (not ours). */
	synchronized Act saved(String key, LocalClips.Clip c) {
		var o = byKey.get(key);
		if (o == null) return Act.NONE;
		if (o.unwanted) return Act.DROP;
		o.clip = c;
		return o.token != null ? Act.UPLOAD : o.unanswered ? Act.BACKLOG : Act.WAIT;
	}

	synchronized String token(String key) {
		var o = byKey.get(key);
		return o == null ? null : o.token;
	}

	synchronized LocalClips.Clip clip(String key) {
		var o = byKey.get(key);
		return o == null ? null : o.clip;
	}

	/** Whether the site's kinds want this moment of ours saved at once (it still decides: one it doesn't order is dropped). */
	static boolean saveNow(JsonObject e, Set<String> kinds, long minDropGp) {
		var kind = Util.str(e, "kind");
		switch (kind) {
			case "raid": return kinds.contains("raid") && "complete".equals(Util.str(e, "stage"));
			case "wipe": return kinds.contains("raid");
			case "chest": return kinds.contains("chest") && Util.bool(e, "purple");
			case "drop":
			case "lootkey": return kinds.contains(kind) && e.has("valueGp") && e.get("valueGp").getAsLong() >= minDropGp;
			case "kill":
			case "pb":
			case "pet":
			case "clog":
			case "death":
			case "pk":
			case "ca": return kinds.contains(kind);
			// Levels: the site decides which are news; its order saves them.
			default: return false;
		}
	}
}
