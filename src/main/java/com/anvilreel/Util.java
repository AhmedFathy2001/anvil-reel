package com.anvilreel;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.Future;
import java.util.regex.Matcher;

/** Small shared helpers, and every line Reel says to the player (msg). */
final class Util {
	private Util() {}

	static final Map<String, String> SAY = new HashMap<>();

	static {
		String[][] rows = {
			{"clipNoObs", "Clip not saved: open OBS to save clips"},
			{"clipNotShown", "Clip skipped: switch OBS to the scene showing this game"},
			{"obsNotShown", "Anvil clips: OBS isn't showing this game right now, so a clip would catch something else. Switch OBS to the scene with this game."},
			{"clipObsFailed", "Clip not saved: check OBS is open and its instant replay is on"},
			{"clipNowhere", "Clip kept on this PC, this Anvil site keeps no clips and has nowhere to post it"},
			{"clipLater", "Clip saved on this PC, sign in to Anvil and press Upload to add it to your profile"},
			{"signInUnreachable", "Couldn't reach {}, check your connection and try again."},
			{"signInBlocked", "Sign-in blocked: the site returned a suspicious login page."},
			{"signInApprove", "Approve code {} in your browser. If it didn't open: {}"},
			{"signInExpired", "The code expired, try again."},
			{"signInDenied", "Sign-in denied on the site."},
			{"signInFailed", "Sign-in failed, try again."},
			{"clip.joined", "Added to the clip you just made"},
			{"clip.limit", "Clip limit reached, try again in {} min"},
			{"clip.none", "No new clip"},
			{"clip.200", "Clip posted"},
			{"clip.201", "Clip saved to your Anvil profile"},
			{"clip.413", "Clip too big to post, kept on this PC"},
			{"clip.204", "Clip kept on this PC, nowhere to post it"},
			{"clip.410", "Clip already posted"},
			{"clip.507", "Your Anvil storage is full, clip kept on this PC to upload later"},
			{"clip.503", "Anvil is busy, clip kept on this PC"},
			{"clip.retry", "Anvil is busy, trying the clip again in a minute"},
			{"clip.other", "Clip not posted ({}), kept on this PC"},
			{"clip.offline", "Couldn't reach Anvil, clip kept on this PC"},
			{"clip.off", "Turn Clips on in your Anvil settings to clip."},
			{"clip.unreadable", "Couldn't read the clip OBS saved"},
			{"hook.posted", "Clip posted to your webhook"},
			{"hook.big", "Clip too big for Discord, posted without the video: lower your OBS bitrate"},
			{"hook.failed", "Couldn't post the clip to your webhook ({}), kept on this PC"},
			{"hook.bad", "Anvil Reel: that isn't a Discord webhook address"},
			{"obsSR", "Anvil clips: to clip each client on its own, install the Source Record plugin in OBS"},
			{"obsHost", "Anvil clips: check the OBS address in Reel's settings (Advanced)"},
			{"obsFolder", "Anvil clips: set OBS's recording path to {} (OBS: Settings, Output, Recording Path). It's copied for you."},
			{"obsDown", "Anvil clips: open OBS to save clips"},
			{"obsPw", "Anvil clips: paste OBS's password in Reel's side panel"},
			{"obsBufOff", "Anvil clips: turn on OBS's instant replay (Reel's side panel can do it for you)"},
			{"obsBufOn", "Anvil clips: turn on OBS's instant replay (in OBS: Settings, Output, Replay Buffer)"},
			{"obsPwBad", "Anvil clips: that OBS password didn't work, paste it again in Reel's side panel"},
			{"recTip", "Recording your session for Anvil"},
			{"liveTip", "Streaming live on Anvil"},
		};
		for (var r : rows) SAY.put(r[0], r[1]);
	}

	static String msg(String key, Object... args) {
		var s = SAY.getOrDefault(key, key);
		for (var a : args) s = s.replaceFirst("\\{}", Matcher.quoteReplacement("" + a));
		return s;
	}

	static long now() { return System.currentTimeMillis(); }

	static boolean empty(String s) { return s == null || s.isEmpty(); }

	/** {key, value, ...} as a JSON object; a null value is left out. */
	static JsonObject obj(Object... kv) {
		var o = new JsonObject();
		for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) o.add((String) kv[i], el(kv[i + 1]));
		return o;
	}

	static JsonElement el(Object v) {
		return v instanceof JsonElement ? (JsonElement) v : v instanceof Number ? new JsonPrimitive((Number) v) : v instanceof Boolean ? new JsonPrimitive((Boolean) v) : new JsonPrimitive(v.toString());
	}

	/**
	 * One "[Anvil Reel]" chat line in Anvil's look: the tag in the site's tag colour, else Anvil gold; the text in
	 * Anvil's info tone (a custom palette's own, a plain look's player text colour) and warnings in its red. The
	 * opaque chatbox is parchment, so Anvil's dark inks there. {@code look}: the config's look, or null.
	 */
	static String chatLine(JsonObject look, String s, boolean warn, boolean opaque) {
		var pal = str(look, "palette");
		String tag = hex(look, "tag"), own = "custom".equals(pal) ? hex(look, warn ? "warn" : "text") : null;
		var text = own != null ? own : warn ? (opaque ? "9e0000" : "ff3b3b") : "plain".equals(pal) ? (opaque ? "000000" : "ffffff") : opaque ? "8f1515" : "ff5c5c";
		return "<col=" + readable(tag != null ? tag : opaque ? "7a5600" : "ffd700", opaque) + ">[Anvil Reel]</col> <col=" + readable(text, opaque) + ">" + net.runelite.client.util.Text.removeTags(s) + "</col>";
	}

	static String hex(JsonObject o, String key) {
		var v = str(o, key).replace("#", "");
		return v.matches("[0-9a-fA-F]{6}") ? v.toLowerCase() : null;
	}

	/** Anvil's ChatPalette.readableHex: a colour mixed towards black (parchment) or white (dark box) until it reads (3:1). */
	static String readable(String hex, boolean opaque) {
		int c = Integer.parseInt(hex, 16), bg = opaque ? 0xC4B48C : 0x262626, m = c;
		for (int i = 1; i <= 20 && contrast(m, bg) < 3; i++) m = mix(c, opaque ? 0 : 0xFFFFFF, i / 20.0);
		return String.format("%06x", m);
	}

	static double contrast(int a, int b) {
		double x = lum(a) + .05, y = lum(b) + .05;
		return Math.max(x, y) / Math.min(x, y);
	}

	static double lum(int c) { return .2126 * ch(c >> 16) + .7152 * ch(c >> 8) + .0722 * ch(c); }

	static double ch(int v) {
		double c = (v & 255) / 255.0;
		return c <= .03928 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
	}

	static int mix(int a, int b, double t) {
		int o = 0;
		for (int s = 16; s >= 0; s -= 8) o |= (int) Math.round((a >> s & 255) * (1 - t) + (b >> s & 255) * t) << s;
		return o;
	}

	static String str(JsonObject o, String key) {
		var e = o == null ? null : o.get(key);
		return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
	}

	static JsonObject obj(JsonObject o, String key) {
		var e = o == null ? null : o.get(key);
		return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
	}

	static JsonArray arr(JsonObject o, String key) {
		var e = o == null ? null : o.get(key);
		return e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
	}

	static boolean bool(JsonObject o, String key) {
		var e = o == null ? null : o.get(key);
		return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
	}

	/** Doubling from firstMs up to capMs, with ±20% jitter (0..1). */
	static long backoffMs(int failures, long firstMs, long capMs, double jitter) {
		if (failures <= 0) return 0;
		long base = firstMs;
		for (int i = 1; i < failures && base < capMs; i++) base *= 2;
		base = Math.min(base, capMs);
		return Math.min(capMs, Math.round(base * (0.8 + 0.4 * Math.max(0, Math.min(1, jitter)))));
	}

	static <T extends Future<?>> T cancel(T f) {
		if (f != null) f.cancel(false);
		return null;
	}
}
