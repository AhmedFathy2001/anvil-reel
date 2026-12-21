package com.anvilreel;

import static com.anvilreel.Util.*;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;

/**
 * Reel's own HTTP client to Anvil (no other plugin is involved). Every call is blocking: callers run it
 * on Reel's executor, never the client thread. Nothing is sent before sign-in except the sign-in itself;
 * not signed in, the only address ever called is the player's own Discord webhook.
 */
@Slf4j
class ReelApi {
	static final String CANONICAL_SITE = "https://anvilosrs.com";
	/** The site in use: always {@link #CANONICAL_SITE} in a hub build; only a local dev launcher changes it. */
	static volatile String site = CANONICAL_SITE;
	static final String VERSION = readVersion();
	static final MediaType JSON = MediaType.parse("application/json");
	/** Discord's own webhook addresses, nothing else. */
	static final Pattern WEBHOOK = Pattern.compile("^https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api/webhooks/\\d+/[\\w-]+$");
	/** Discord's upload limit for a webhook on a server without boosts. */
	static final long WEBHOOK_MAX_BYTES = 10L << 20;

	final OkHttpClient http;
	final Gson gson;
	volatile String token, rsn, accountHash;
	/** The push socket's host (the config's pushHost), when it is a subdomain of the site; viaSite after it would not connect. */
	volatile String pushHost;
	volatile boolean pushViaSite;

	ReelApi(OkHttpClient http, Gson gson) {
		// Never follow a redirect: the identity headers must not travel to another host.
		this.http = http == null ? null : http.newBuilder().followRedirects(false).followSslRedirects(false).build();
		this.gson = gson;
	}

	static String readVersion() {
		try (var in = ReelApi.class.getResourceAsStream("version.txt")) {
			return in == null ? "unknown" : new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
		} catch (IOException e) {
			return "unknown";
		}
	}

	/** The most the site may send back: a page, or a still. */
	static final long MAX_BODY = 1L << 20, MAX_IMAGE = 256L << 10;
	static final Pattern SITE_PATH = Pattern.compile("/(?!/)[A-Za-z0-9/_\\-.?=&%#~]{0,199}");

	/** A site-relative path from the site's own reply, safe to join to the site address; null when it is anything else. */
	static String sitePath(String p) { return p != null && SITE_PATH.matcher(p).matches() ? p : null; }

	/** Only a link on the site itself ever goes to the browser. */
	static boolean onSite(String url) {
		var u = url == null ? null : HttpUrl.parse(url);
		var s = HttpUrl.parse(site);
		return u != null && s != null && u.host().equals(s.host());
	}

	/** At most {@code max} bytes of a body, or null when it is bigger. */
	static byte[] bounded(ResponseBody body, long max) throws IOException {
		var src = body.source();
		src.request(max + 1);
		return src.getBuffer().size() > max ? null : src.readByteArray();
	}

	boolean signedIn() { return !empty(token); }

	Request.Builder plain(String path) { return new Request.Builder().url(site + path).header("X-Anvil-Reel-Version", VERSION); }

	/** Signed in, as the logged-in character. */
	Request.Builder req(String path) { return reqAs(path, rsn, accountHash); }

	/** Signed in, as a given character (a recording saved on this PC is of the character that made it). */
	Request.Builder reqAs(String path, String rsn, String accountHash) {
		var b = plain(path).header("Authorization", "Bearer " + token);
		if (!empty(rsn)) b.header("X-RSN", rsn);
		if (!empty(accountHash)) b.header("X-Account-Hash", accountHash);
		return b;
	}

	/**
	 * Every request goes out here. Not signed in, nothing reaches Anvil (an IOException instead) except the
	 * sign-in the person pressed; the player's own webhook is not Anvil.
	 */
	Call send(Request r) throws IOException {
		if (!signedIn() && toSite(r.url()) && !r.url().encodedPath().startsWith("/api/plugin/auth/")) throw new IOException("Not signed in to Anvil");
		return http.newCall(r);
	}

	/** Anvil or one of its subdomains. */
	static boolean toSite(HttpUrl u) {
		var s = HttpUrl.parse(site);
		if (s == null) return true;
		var h = u.host();
		return h.equals(s.host()) || h.endsWith("." + s.host());
	}

	/** The status, and the body when it is JSON; an IOException when the site wasn't reached. */
	Object[] call(Request r) throws IOException {
		try (var res = send(r).execute()) {
			var raw = res.body() == null ? new byte[0] : bounded(res.body(), MAX_BODY);
			if (raw == null) throw new IOException("Reply too big");
			var b = new String(raw, StandardCharsets.UTF_8);
			JsonObject o = null;
			try {
				var e = new JsonParser().parse(b);
				if (e.isJsonObject()) o = e.getAsJsonObject();
			} catch (RuntimeException ignored) {
			}
			return new Object[]{res.code(), o};
		}
	}

	JsonObject ok(Request r) {
		try {
			var a = call(r);
			return (int) a[0] == 200 ? (JsonObject) a[1] : null;
		} catch (IOException e) {
			return null;
		}
	}

	// ---- Sign-in (the site's device flow; the token is minted for Reel only) ----

	JsonObject authStart() { return ok(plain("/api/plugin/auth/start").post(RequestBody.create(JSON, "{\"client\":\"reel\"}")).build()); }

	JsonObject authPoll(String code) { return ok(plain("/api/plugin/auth/poll").post(RequestBody.create(JSON, obj("device_code", code).toString())).build()); }

	/** Ends this sign-in on the site (best effort). */
	void signOut() {
		if (!signedIn()) return;
		ok(req("/api/plugin/auth/signout").post(RequestBody.create(JSON, "{}")).build());
	}

	// ---- The Live and Clips tabs (signed in only) ----

	/** A page of the Live or Clips tab, as the played character: {status, body}. Signed in only. */
	Object[] browse(String path) throws IOException { return call(req(path).get().build()); }

	/** A small still for a row (a site path); null unless it is a JPEG or PNG under 256 KB. */
	byte[] image(String path) throws IOException {
		if (path == null || !path.startsWith("/api/")) return null;
		try (var res = send(req(path).get().build()).execute()) {
			var body = res.body();
			var type = body == null || body.contentType() == null ? "" : body.contentType().toString();
			if (res.code() != 200 || !(type.startsWith("image/jpeg") || type.startsWith("image/png")) || body.contentLength() > MAX_IMAGE) return null;
			return bounded(body, MAX_IMAGE);
		}
	}

	/** GET /api/reel/me/live: your own stream running now ({key, url, startedAtMs, viewers}), or null. */
	JsonObject myLive() {
		var o = signedIn() ? ok(req("/api/reel/me/live").get().build()) : null;
		return o != null && o.get("live") != null && o.get("live").isJsonObject() ? o.getAsJsonObject("live") : null;
	}

	// ---- Signed in ----

	/** GET /api/reel/config: every setting, from the person's Anvil settings. Null on failure. */
	JsonObject config() { return signedIn() ? ok(req("/api/reel/config").get().build()) : null; }

	/** Start or Stop recording pressed: the site's Record session follows. */
	void session(boolean on) { if (signedIn()) ok(req("/api/reel/config").post(RequestBody.create(JSON, obj("session", on).toString())).build()); }

	/** The old "Clan chat on public live" switch, on: the site's clan chat on live follows, unless set there already. Whether it landed. */
	boolean liveClanChat() { return signedIn() && ok(req("/api/reel/config").post(RequestBody.create(JSON, obj("liveClanChat", true).toString())).build()) != null; }

	/** POST /api/plugin/event: {status, reply}. */
	Object[] events(JsonArray events) throws IOException { return events(events, false); }

	/** backlog: moments clipped while signed out, sent later for their clips only. */
	Object[] events(JsonArray events, boolean backlog) throws IOException { return eventsAs(events, backlog, rsn, accountHash); }

	/** As the character a kept clip is of (the site refuses one this login doesn't own). */
	Object[] eventsAs(JsonArray events, boolean backlog, String rsn, String accountHash) throws IOException {
		var b = reqAs("/api/plugin/event", rsn, accountHash).post(RequestBody.create(JSON, obj("events", events).toString()));
		if (backlog) b.header("X-Reel-Backlog", "1");
		return call(b.build());
	}

	/** POST /api/reel/status: where the player's OBS stands (ObsSetup.State's wire name), for the site's /reel/obs steps. */
	void obsStatus(String obs, int bufferSec) {
		if (signedIn()) ok(req("/api/reel/status").post(RequestBody.create(JSON, obj("obs", obs, "bufferSec", bufferSec > 0 ? bufferSec : null).toString())).build());
	}

	/** GET /api/plugin/clips/missed: back on the push socket, the clip orders of the last {@code ms} it may have missed. Null on failure. */
	JsonObject missedClips(long ms) { return signedIn() ? ok(req("/api/plugin/clips/missed?ms=" + ms).get().build()) : null; }

	/** POST /api/plugin/clip: an OBS clip under the site's one-use token for it. The status. */
	int postClip(String name, byte[] data, String clipToken) throws IOException { return postClip(name, data, clipToken, false); }

	/** backlog: a clip kept on this PC, refused 507 rather than making room. 201: kept on the site, posted nowhere (200 {kept}). */
	int postClip(String name, byte[] data, String clipToken, boolean backlog) throws IOException {
		var r = sendClip(name, data, clipToken, backlog);
		var o = (JsonObject) r[1];
		return (int) r[0] == 200 && o != null && o.has("kept") && o.get("kept").getAsBoolean() ? 201 : (int) r[0];
	}

	/** The same, with the reply: {status, body}. */
	Object[] sendClip(String name, byte[] data, String clipToken, boolean backlog) throws IOException { return sendClipAs(name, data, clipToken, backlog, rsn, accountHash); }

	Object[] sendClipAs(String name, byte[] data, String clipToken, boolean backlog, String rsn, String accountHash) throws IOException {
		var body = new MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("payload_json", obj("token", clipToken).toString())
			.addFormDataPart("file", name, RequestBody.create(MediaType.parse(ObsClips.TYPES.get(ObsClips.ext(name))), data)).build();
		var b = reqAs("/api/plugin/clip", rsn, accountHash).post(body);
		if (backlog) b.header("X-Reel-Backlog", "1");
		return call(b.build());
	}

	/** POST /api/plugin/replay: a clip's scene replay, a session chunk or a live batch, under its token. The status. */
	int postReplay(byte[] gz, String replayToken) throws IOException {
		return (int) call(req("/api/plugin/replay").header("X-Replay-Token", replayToken).post(RequestBody.create(MediaType.parse("application/gzip"), gz)).build())[0];
	}

	/**
	 * The push socket, with no ticket fetched first: the push server asks the ticket route itself with
	 * these headers, and a Reel token's ticket hears only this character's clip orders.
	 */
	WebSocket openPush(WebSocketListener listener) {
		if (!signedIn()) return null;
		var url = HttpUrl.parse(site + "/api/plugin/push/ws");
		if (url == null) return null;
		var h = pushHost;
		if (!pushViaSite && h != null && h.endsWith("." + url.host())) url = url.newBuilder().host(h).build();
		return http.newWebSocket(req("").url(url).header("X-Anvil-Ticket-Path", "/api/plugin/push/ticket?reel=1").build(), listener);
	}

	// ---- Not signed in: the player's own webhook ----

	static boolean webhookOk(String url) { return url != null && WEBHOOK.matcher(url.trim()).matches(); }

	/**
	 * A clip to the player's own Discord webhook. Too big for Discord (Reel can't re-encode it): the
	 * caption goes alone, with the note. The status (0: not a webhook address).
	 */
	int postWebhook(String url, String caption, String name, byte[] video, String tooBig) throws IOException {
		if (!webhookOk(url)) return 0;
		var big = video == null || video.length > WEBHOOK_MAX_BYTES;
		var content = big && tooBig != null ? caption + "\n" + tooBig : caption;
		var b = new MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("payload_json", obj("content", content.length() > 1900 ? content.substring(0, 1900) : content, "allowed_mentions", obj("parse", new JsonArray())).toString());
		if (!big) b.addFormDataPart("files[0]", name, RequestBody.create(MediaType.parse(ObsClips.TYPES.getOrDefault(ObsClips.ext(name), "video/mp4")), video));
		return (int) call(new Request.Builder().url(url.trim()).post(b.build()).build())[0];
	}
}
