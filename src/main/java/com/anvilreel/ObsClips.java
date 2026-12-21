package com.anvilreel;

import static com.anvilreel.Util.*;
import com.google.gson.*;
import java.net.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.*;
import lombok.*;
import lombok.extern.slf4j.*;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.OSType;
import okhttp3.*;


/**
 * Our own minimal obs-websocket v5 client: Hello, Identify (SHA-256 auth when OBS asks), then
 * GetReplayBufferStatus, subscribed to Outputs (and Vendors) for ReplayBufferStateChanged and ReplayBufferSaved.
 * The site decides everything else: whether clips are on ({@code me.clips}) and when to save (the
 * moments reply's {@code clips}). This only saves the buffer and hands back the file OBS names.
 * Two clients on one PC: we find the input capturing our window ("RuneLite - name") and either save
 * its own Source Record buffer ({@code me.clipsPerWindow}) or save the main one only while it's live.
 * OBS saves where the player set it up; its folder is never changed. Only the file OBS names for a save
 * we asked for is taken (LocalClips moves it into Reel's folder).
 */
@Slf4j
@RequiredArgsConstructor
class ObsClips extends WebSocketListener {
	/** What TripWarnOverlay shows while clips are on and OBS can't take one; null when fine. */
	static volatile String warn;
	static final String F = "Anvil clips", SR = msg("obsSR");
	static final Map<String, String> TYPES = Map.of("mp4", "video/mp4", "mkv", "video/x-matroska", "mov", "video/quicktime", "webm", "video/webm");
	final OkHttpClient http;
	/** (savedReplayPath, the site's token for it, or null). Called on the socket's thread. */
	final BiConsumer<String, String> saved;
	WebSocket ws;
	String pw;
	/** batchAt: when the last save's tokens ({@code batch}) were asked, and its file once OBS names it: saves due within 5s share one. */
	long nextTry, batchAt;
	List<String> batch;
	String path,
	/** Our RSN, the OBS input capturing this client (null = unidentified); per-window wanted, no Source Record, Identified, last save via Source Record. */
		name, src;
	/** other: OBS captures another RuneLite client by its title, and nothing captures ours. */
	boolean perWin, noSR, up, vend, other;
	/**
	 * OBS's recording folders the player trusts: the first OBS reported (GetRecordDirectory, our Source Record filter's path),
	 * then any other only once the player says yes ({@code confirm}); kept by {@code trust}. A clip is only taken from inside
	 * one. What OBS says is never trusted alone: a peer posing as OBS could name any folder.
	 */
	final Set<String> roots = java.util.concurrent.ConcurrentHashMap.newKeySet();
	volatile Consumer<String> trust = r -> {}, confirm = r -> {};
	/** OBS's replay file names: "Replay 2026-12-12 20-15-03.mkv", or Source Record's own "2026-12-12 20-15-03.mp4" (it may ignore our name format). */
	static final Pattern REPLAY = Pattern.compile("(?i)(Replay [^/\\\\]+|[^/\\\\]*\\d{4}-\\d{2}-\\d{2}[^/\\\\]*)\\.(mkv|mp4|mov|webm)");
	/** May Reel add to OBS (a Source Record filter; a scene with a window capture of this client)? Asked once ({@code ask}) before it does. */
	volatile boolean mayAdd;
	volatile Runnable ask = () -> {};
	/** say: a chat line for the player (why a clip didn't happen). */
	volatile Consumer<String> say = s -> {};
	/** started, srStarted: buffers we started (OBS's main one, our Source Record filter's): stopped again when RuneLite closes. Inputs left to check. */
	boolean started, srStarted;
	int left;
	/** Where OBS stands, for the setup steps (ObsSetup), and its replay buffer's length (s, 0 unknown). */
	volatile ObsSetup.State state = ObsSetup.State.UNREACHABLE;
	volatile int bufferSec;
	/** OBS's recording folder is one Reel refuses (narrow); the buffer is running; the output mode's settings category. */
	boolean folderBad, active;
	String cat;
	/** "Let Reel set it up" asked for this buffer length (0: not asked); a running buffer is restarted to take a new length. */
	int want;
	boolean restart;
	/** Main buffer: was this client in OBS's live scene at the last look (null: not looked yet)? Said once when it isn't. */
	Boolean seen;
	/** Inputs in OBS's order; those titled ours, scored (2 per window-class point, +1 with a picture); any RuneLite title seen; the source last said to show nothing. */
	List<String> names = List.of();
	final Map<String, Integer> cands = new HashMap<>();
	boolean rl;
	String blank;
	/** This client's X window class: AWT names it after the main class (net-runelite-client-RuneLite); null when unknown. */
	String us = cls(System.getProperty("sun.java.command", ""));

	static String cls(String cmd) {
		var m = cmd.split(" ")[0];
		return m.isEmpty() || m.contains("/") || m.contains("\\") || m.endsWith(".jar") ? null : m.replace('.', '-');
	}

	/** A capture's window class against ours: 2 the same, 0 another client's, 1 can't tell (Windows' "title:SunAwtFrame:exe" is every Java window's). */
	static int score(String cw, String us) {
		var p = cw == null ? new String[0] : cw.split("\r\n");
		return p.length < 3 || us == null ? 1 : p[2].equals(us) ? 2 : 0;
	}

	/** Executor, every 5s: connect while {@code on} (a failure waits 5s: OBS opened later is found quickly), close when not. */
	synchronized void tick(boolean on, boolean perWin, String name, String host, int port, String password) {
		// A new character, or per-window just turned on: find our input (and its filter) again.
		var again = !Objects.equals(name, this.name) || perWin && !this.perWin;
		// Per-window just turned off: the main buffer takes over, so check its folder and stop our filter's buffer.
		var off = !perWin && this.perWin;
		this.perWin = perWin;
		this.name = name;
		// Per-window switched off: its "install Source Record" warning goes with it.
		if (!perWin && SR.equals(warn)) warn = null;
		if (!on) close();
		else if (host == null || host.isBlank()) warn = msg("obsHost");
		else if (ws == null && now() >= nextTry && !thisPc(host)) failed(null);
		else if (ws == null && now() >= nextTry) try {
			pw = password;
			up = noSR = false;
			src = null;
			ws = http.newWebSocket(new Request.Builder().url("ws://" + host + ":" + port).build(), this);
		} catch (IllegalArgumentException e) {
			failed(null);
		}
		if (!up || ws == null) return;
		if (again) {
			src = null;
			find(ws);
		}
		if (off) {
			if (srStarted && src != null) sr("stop");
			srStarted = false;
			shown(ws);
		}

	}

	/** Asks for every input's settings, to find the one capturing our window. */
	void find(WebSocket w) {
		other = false;
		if (name != null) ask(w, "GetInputList", "a");
	}

	/** Source Record's replay buffer for our input: "stop" or "save". */
	void sr(String req) { ask(ws, "CallVendorRequest", "a", "vendorName", "source-record", "requestType", "replay_buffer_" + req, "requestData", obj("source", src, "filter", F)); }

	static String norm(String p) { return p.replace('\\', '/').replaceAll("/+$", ""); }

	/** Closing: the buffers we started stopped (one they had running before stays on). */
	synchronized void restore() {
		if (ws == null || !up) return;
		if (started) ask(ws, "StopReplayBuffer", "a");
		if (srStarted && src != null) sr("stop");
	}

	void tell(String k) { say.accept(msg(k)); }

	/** Nothing of ours is on screen to clip: the waiting save is dropped. */
	void notShown() {
		tell("clipNotShown");
		batch = null;
	}


	/** Main buffer only: is this client in OBS's live scene? (Source Record records our window whatever is live.) */
	void shown(WebSocket w) {
		if (perWin && !noSR || name == null) return;
		if (src != null) ask(w, "GetSourceActive", "w", "sourceName", src);
		else if (other) look(false);
	}

	/** Said once each time it stops being shown, so the player can fix it before a clip, not after. */
	void look(boolean on) {
		if (!on && !Boolean.FALSE.equals(seen)) tell("obsNotShown");
		seen = on;
	}

	synchronized void close() {
		if (ws != null) ws.close(1000, null);
		ws = null;
		up = false;
		warn = null;
		batch = null;
		nextTry = 0;
	}

	synchronized void failed(String why) {
		ws = null;
		up = false;
		active = false;
		state = msg("obsPw").equals(why) || msg("obsPwBad").equals(why) ? ObsSetup.State.BAD_PASSWORD : ObsSetup.State.UNREACHABLE;
		warn = why != null ? why : msg("obsDown");
		nextTry = now() + 5_000;
	}

	/** Executor, at the clip's saveAt. */
	synchronized void save(String token) {
		if (ws == null) {
			tell("clipNoObs");
			return;
		}
		var now = now();
		if (batch != null && now - batchAt < 5_000) {
			if (path == null) batch.add(token);
			else saved.accept(path, token);
			return;
		}
		batch = new ArrayList<>();
		batch.add(token);
		batchAt = now;
		path = null;
		// A source with no picture (window closed, or hidden) records black: checked first.
		if (src != null) ask(ws, "GetSourceScreenshot", "s", "sourceName", src, "imageFormat", "png", "imageWidth", 8);
		else go();
	}

	void go() {
		vend = perWin && src != null && !noSR;
		if (vend) sr("save");
		else main(ws);
	}

	/** Every input has answered: each titled ours is checked for a picture. */
	void shots(WebSocket w) {
		left = cands.size();
		for (var n : cands.keySet()) ask(w, "GetSourceScreenshot", "v" + n, "sourceName", n, "imageFormat", "png", "imageWidth", 8);
		if (left > 0) return;
		src = null;
		other = rl;
		none(w);
		shown(w);
	}

	/** Ours: the best score (our window class first, then a picture), the first in OBS's order on a tie. */
	void pick(WebSocket w) {
		String best = null;
		for (var n : names) if (cands.containsKey(n) && (best == null || cands.get(n) > cands.get(best))) best = n;
		if (best == null) return;
		var dark = cands.get(best) % 2 == 0;
		if (dark && !best.equals(blank)) say.accept(msg("Anvil clips: OBS's source \"{}\" shows nothing (its window isn't open, or it's hidden), so clips are skipped", best));
		blank = dark ? best : null;
		if (best.equals(src)) return;
		if (srStarted && src != null) sr("stop");
		filter(w, best);
	}

	/**
	 * "Let Reel set it up", after the player said yes: replay buffer on in OBS's output settings, long enough for {@code sec},
	 * started (restarted for a new length); on Windows, when nothing captures this client, a scene of its own with a window
	 * capture, shown only if the live scene is empty. Nothing else in OBS, and none of the player's other scenes, is touched.
	 * False when OBS isn't connected.
	 */
	synchronized boolean setUp(int sec) {
		if (ws == null || !up) return false;
		want = sec;
		ask(ws, "GetProfileParameter", "M", "parameterCategory", "Output", "parameterName", "Mode");
		if (src == null && !other && name != null && OSType.getOSType() == OSType.Windows) {
			ask(ws, "CreateScene", "a", "sceneName", "Anvil clips");
			ask(ws, "CreateInput", "c", "sceneName", "Anvil clips", "inputName", "Anvil " + name, "inputKind", "window_capture",
				"inputSettings", obj("window", "RuneLite - " + name + ":SunAwtFrame:", "priority", 1));
			ask(ws, "GetCurrentProgramScene", "p");
		}
		return true;
	}

	/** The setup's test: a clip saved now (its file comes back under token "?test", never kept or sent). */
	synchronized boolean test() {
		if (ws == null || !up) return false;
		save("?test");
		return true;
	}

	/** The buffer's state as OBS reports it, for the steps. */
	void buffer(boolean on) {
		active = on;
		state = !on ? ObsSetup.State.NO_BUFFER : folderBad ? ObsSetup.State.BAD_FOLDER : ObsSetup.State.READY;
	}

	/** Our input found: per-window, its Source Record filter (saving where Source Record's own settings say). */
	void filter(WebSocket w, String s) {
		src = s;
		if (perWin && !noSR && !mayAdd) {
			// Not yet allowed to add the filter: asked, and the main buffer clips meanwhile.
			ask.run();
			noSR = true;
		}
		if (!perWin || noSR) {
			shown(w);
			return;
		}
		var set = obj("replay_buffer", true, "replay_duration", 20, "record_mode", 0, "stream_mode", 0, "filename_formatting", "Replay %CCYY-%MM-%DD %hh-%mm-%ss");
		ask(w, "CreateSourceFilter", "a", "sourceName", s, "filterName", F, "filterKind", "source_record_filter", "filterSettings", set);
		ask(w, "SetSourceFilterSettings", "a", "sourceName", s, "filterName", F, "filterSettings", set);
		// Where Source Record saves (its own setting): a folder clips may come from.
		ask(w, "GetSourceFilter", "f", "sourceName", s, "filterName", F);
		// A running buffer keeps its old folder until restarted.
		ask(w, "CallVendorRequest", "r", "vendorName", "source-record", "requestType", "replay_buffer_start", "requestData", obj("source", s, "filter", F, "stop_existing", true));
		srStarted = true;
	}

	/** No capture of this client in OBS. On Windows, per-window: a scene of its own (never shown) with a window capture by title. */
	void none(WebSocket w) {
		if (!perWin || noSR || name == null || OSType.getOSType() != OSType.Windows) return;
		if (!mayAdd) {
			ask.run();
			return;
		}
		ask(w, "CreateScene", "a", "sceneName", "Anvil captures");
		ask(w, "CreateInput", "a", "sceneName", "Anvil captures", "inputName", "Anvil " + name, "inputKind", "window_capture",
			"inputSettings", obj("window", "RuneLite - " + name + ":SunAwtFrame:", "priority", 1));
	}

	/** A video file's absolute path, as OBS names one (no way around through . or ..). */
	static boolean video(String p) {
		if (p == null || !TYPES.containsKey(ext(p))) return false;
		var n = norm(p);
		if (!n.startsWith("/") && !n.matches("(?i)[a-z]:/.*")) return false;
		for (var g : n.split("/+")) if (g.equals(".") || g.equals("..")) return false;
		return true;
	}

	/** The main buffer; with our input known, only once OBS says it's live (else the clip shows another client). */
	void main(WebSocket w) {
		vend = false;
		// OBS records another client and not this one: its buffer would be the wrong game.
		if (src == null && other) notShown();
		else if (src == null) ask(w, "SaveReplayBuffer", "a");
		else ask(w, "GetSourceActive", "a", "sourceName", src);
	}

	void got(String p) {
		if (batch == null || path != null) return;
		path = p;
		for (var t : batch) saved.accept(p, t);
	}

	static boolean ok(JsonObject d) { return "true".equals(str(obj(d, "requestStatus"), "result")); }

	public synchronized void onMessage(WebSocket w, String text) {
		try {
			var m = new JsonParser().parse(text).getAsJsonObject();
			var d = m.getAsJsonObject("d");
			var op = m.get("op").getAsInt();
			var type = str(d, op == 5 ? "eventType" : "requestType");
			var data = obj(d, op == 5 ? "eventData" : "responseData");
			var rid = str(d, "requestId");

			if (op == 0) {
				// Scenes (4), Outputs (64), SceneItems (128: shown or hidden), Vendors (512).
				var id = obj("rpcVersion", 1, "eventSubscriptions", 4 | 64 | 128 | 512);
				var a = obj(d, "authentication");
				if (a != null && (pw == null || pw.isEmpty())) {
					// OBS wants a password and none is set: say which, not "refused".
					failed(msg("obsPw"));
					w.close(1000, null);
					return;
				}
				if (a != null) id.addProperty("authentication", auth(pw, str(a, "salt"), str(a, "challenge")));
				send(w, 1, id);
			} else if (op == 2) {
				up = true;
				find(w);
				ask(w, "GetReplayBufferStatus", "a");
				ask(w, "GetRecordDirectory", "d");
			} else if ("GetProfileParameter".equals(type) && ok(d) && ("m".equals(rid) || "M".equals(rid))) {
				cat = "Advanced".equals(str(data, "parameterValue")) ? "AdvOut" : "SimpleOutput";
				if ("M".equals(rid) && want > 0) {
					ask(w, "SetProfileParameter", "a", "parameterCategory", cat, "parameterName", "RecRB", "parameterValue", "true");
					boolean longer = bufferSec < want;
					if (longer) ask(w, "SetProfileParameter", "a", "parameterCategory", cat, "parameterName", "RecRBTime", "parameterValue", "" + want);
					if (longer) bufferSec = want;
					if (active && longer) {
						restart = true;
						ask(w, "StopReplayBuffer", "a");
					} else if (!active) ask(w, "StartReplayBuffer", "a");
					started = true;
					want = 0;
				}
				ask(w, "GetProfileParameter", "t", "parameterCategory", cat, "parameterName", "RecRBTime");
			} else if ("GetProfileParameter".equals(type) && "t".equals(rid) && ok(d)) {
				try {
					bufferSec = Integer.parseInt(str(data, "parameterValue").trim());
				} catch (NumberFormatException e) {
					bufferSec = 0;
				}
			} else if ("GetCurrentProgramScene".equals(type) && ok(d)) ask(w, "GetSceneItemList", "p", "sceneName", str(data, "currentProgramSceneName"));
			// The live scene is empty: show ours. A scene with anything in it is the player's, left alone.
			else if ("GetSceneItemList".equals(type) && "p".equals(rid) && ok(d) && data.getAsJsonArray("sceneItems").size() == 0) ask(w, "SetCurrentProgramScene", "a", "sceneName", "Anvil clips");
			else if ("CreateInput".equals(type) && "c".equals(rid)) find(w);
			else if ("GetRecordDirectory".equals(type) && ok(d)) offer(str(data, "recordDirectory"));
			else if ("GetSourceFilter".equals(type) && ok(d) && !str(obj(data, "filterSettings"), "path").isEmpty()) offer(str(obj(data, "filterSettings"), "path"));
			else if ("GetInputList".equals(type)) {
				names = new ArrayList<>();
				cands.clear();
				rl = false;
				for (var i : data.getAsJsonArray("inputs")) names.add(str(i.getAsJsonObject(), "inputName"));
				left = names.size();
				if (left == 0) shots(w);
				for (var n : names) ask(w, "GetInputSettings", n, "inputName", n);
			} else if ("GetInputSettings".equals(type)) {
				// Window/game capture keep the title in "window" (Windows) or "capture_window" (Linux); Bob mustn't match Bob2.
				// Several with our title (a dev client, two clients on one account): all kept, scored by window class.
				var s = obj(data, "inputSettings");
				var set = "" + s;
				rl |= set.contains("RuneLite - ");
				if (name != null && Pattern.compile("RuneLite - " + Pattern.quote(name.replace('\u00a0', ' ')) + "(?![\\w -])").matcher(set.replace('\u00a0', ' ')).find()) cands.put(rid, 2 * score(str(s, "capture_window"), us));
				if (--left == 0) shots(w);
			} else if ("GetSourceScreenshot".equals(type) && "s".equals(rid)) {
				// The save's check: no picture, no clip (not from the main buffer either); ours is looked for again.
				if (ok(d)) go();
				else {
					say.accept(msg("Clip skipped: OBS's source \"{}\" shows nothing (its window isn't open, or it's hidden)", src));
					blank = src;
					batch = null;
					find(w);
				}
			} else if ("GetSourceScreenshot".equals(type) && cands.containsKey(rid.substring(1))) {
				// A capture of a missing (or hidden) window is 0x0: OBS can't render it.
				if (ok(d)) cands.merge(rid.substring(1), 1, Integer::sum);
				if (--left == 0) pick(w);
			} else if ("CreateInput".equals(type) && ok(d)) filter(w, "Anvil " + name); else if ("CreateSourceFilter".equals(type) && !ok(d) && !"601".equals(str(obj(d, "requestStatus"), "code"))) {
				// 601: it's there from before. Anything else: no Source Record, so the main buffer it is.
				noSR = true;
				shown(w);
				if (w == ws && warn == null) warn = SR;
			} else if ("CallVendorRequest".equals(type) && !ok(d) && !"r".equals(rid)) main(w);
			else if ("GetSourceActive".equals(type) && "w".equals(rid)) look(ok(d) && "true".equals(str(data, "videoActive")));
			else if ("CurrentProgramSceneChanged".equals(type) || "SceneItemEnableStateChanged".equals(type)) shown(w);
			else if ("GetSourceActive".equals(type)) {
				if (!ok(d)) src = null;
				if (src == null || "true".equals(str(data, "videoActive"))) ask(w, "SaveReplayBuffer", "a");
				else notShown();
			} else if ("VendorEvent".equals(type)) {
				// Source Record tells every client of every save; ours names our input.
				var e = obj(data, "eventData");
				if (vend && src != null && "source-record".equals(str(data, "vendorName")) && "replay_buffer_saved".equals(str(data, "eventType")) && src.equals(str(e, "source"))) {
					if (video(str(e, "path"))) got(str(e, "path"));
				}
			} else if (type.equals("GetReplayBufferStatus") || type.equals("ReplayBufferStateChanged")) {
				// Is it recording? On connect only, start it when it isn't: one the player stops later stays stopped.
				var on = "true".equals(str(data, "outputActive"));
				if (w == ws) {
					warn = !on ? msg("obsBufOff") : perWin && noSR ? SR : null;
					buffer(on);
				}
				// Its length, read (never changed here) once the status is known: for "OBS ready, buffer 30 s".
				if (op == 7) ask(w, "GetProfileParameter", "m", "parameterCategory", "Output", "parameterName", "Mode");
				// Stopped to take a new length: started again.
				if (!on && restart && op == 5 && "OBS_WEBSOCKET_OUTPUT_STOPPED".equals(str(data, "outputState"))) {
					restart = false;
					ask(w, "StartReplayBuffer", "a");
				}
				// On connect only, and only once the player let Reel set OBS up: a stopped buffer is started (and stopped again when RuneLite closes).
				if (op == 7 && "a".equals(rid) && !on && mayAdd) {
					ask(w, "StartReplayBuffer", "a");
					started = true;
				}
			} else if ("StartReplayBuffer".equals(type) && !ok(d)) {
				if (w == ws) warn = msg("obsBufOn");
			} else if ("ReplayBufferSaved".equals(type)) {
				// OBS tells every client it has; only a save we asked for is ours (got: one per batch).
				var p = str(data, "savedReplayPath");
				if (!vend && video(p)) got(p);
			} else if ("SaveReplayBuffer".equals(type) && !ok(d)) {
				batch = null;
				tell("clipObsFailed");
			}
		} catch (RuntimeException ignored) {
		}
	}

	public void onClosing(WebSocket w, int code, String reason) {
		w.close(1000, null);
		synchronized (this) {
			if (w == ws) failed(code == 4009 ? msg("obsPwBad") : null);
		}
	}

	public synchronized void onFailure(WebSocket w, Throwable t, Response r) { if (w == ws) failed(null); }

	static void send(WebSocket w, int op, JsonObject d) { w.send(obj("op", op, "d", d).toString()); }

	/** An op-6 request: its type, its id, and its requestData as key/value pairs (none: no requestData). */
	static void ask(WebSocket w, String type, String id, Object... data) {
		var d = obj("requestType", type, "requestId", id);
		if (data.length > 0) d.add("requestData", obj(data));
		send(w, 6, d);
	}

	/** obs-websocket v5: base64(sha256(base64(sha256(password + salt)) + challenge)). */
	static String auth(String pw, String salt, String challenge) {
		try {
			var sha = MessageDigest.getInstance("SHA-256");
			var b64 = Base64.getEncoder();
			var secret = b64.encodeToString(sha.digest((pw + salt).getBytes(StandardCharsets.UTF_8)));
			return b64.encodeToString(sha.digest((secret + challenge).getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * The saved clip, only when it's what OBS just saved for us: OBS on this computer (loopback), a video file
	 * (not a link) of a sane size, made after we asked for the save, inside one of OBS's own recording folders
	 * (by its real path) -- so a peer posing as OBS can't name some other file. The folder it's in, else null.
	 */
	/** A folder OBS reports: never one too broad; the first is kept, a different one waits for the player's yes. */
	synchronized void offer(String dir) {
		folderBad = !narrow(dir);
		if (folderBad && state == ObsSetup.State.READY) state = ObsSetup.State.BAD_FOLDER;
		if (!folderBad && state == ObsSetup.State.BAD_FOLDER) state = active ? ObsSetup.State.READY : ObsSetup.State.NO_BUFFER;
		if (folderBad || roots.contains(dir)) return;
		if (roots.isEmpty()) {
			roots.add(dir);
			trust.accept(dir);
		} else confirm.accept(dir);
	}

	/** A folder clips may come from: not a drive's root, not the home folder itself, at least two levels deep (real path). */
	static boolean narrow(String dir) {
		try {
			var r = java.nio.file.Paths.get(dir).toRealPath();
			var home = java.nio.file.Paths.get(System.getProperty("user.home")).toRealPath();
			return r.getNameCount() >= 2 && !r.equals(home) && !home.startsWith(r);
		} catch (Exception e) {
			return false;
		}
	}

	/** OBS on this computer: localhost, or one of its own network addresses. Resolved on the executor, never the client thread. */
	static boolean thisPc(String host) {
		try {
			var a = InetAddress.getByName(host.replaceAll("[\\[\\]]", ""));
			return a.isLoopbackAddress() || NetworkInterface.getByInetAddress(a) != null;
		} catch (Exception e) {
			return false;
		}
	}

	String clip(String host, String path) {
		try {
			if (!thisPc(host) || !video(path) || !REPLAY.matcher(java.nio.file.Paths.get(path).getFileName().toString()).matches()) return null;
			var at = java.nio.file.Files.readAttributes(java.nio.file.Paths.get(path), java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
			if (!at.isRegularFile() || at.size() <= 0 || at.size() >= 4L << 30 || at.creationTime().toMillis() < batchAt - 2_000 || now() - at.lastModifiedTime().toMillis() > 120_000) return null;
			for (var r : roots) if (inside(path, r) != null) return r;
		} catch (Exception e) {
		}
		return null;
	}

	/**
	 * The file at {@code path}, when it's a plain file (not a link) whose real folder is inside {@code root}. The only
	 * place Reel reaches outside RuneLite's folder: one clip OBS saved for it, in OBS's own recording folder.
	 */
	static Filepath inside(String path, String root) {
		try {
			var p = java.nio.file.Paths.get(path);
			var a = java.nio.file.Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
			var dir = p.getParent().toRealPath();
			if (!a.isRegularFile() || root == null || !narrow(root) || !dir.startsWith(java.nio.file.Paths.get(root).toRealPath())) return null;
			return Filepath.Unchecked.getRooted(dir).join(p.getFileName().toString());
		} catch (Exception e) {
			return null;
		}
	}

	static String ext(String path) { return path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT); }
}
