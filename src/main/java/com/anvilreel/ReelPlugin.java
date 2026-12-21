package com.anvilreel;

import static com.anvilreel.Util.*;
import static java.util.concurrent.TimeUnit.*;
import com.google.gson.*;
import com.google.inject.Provides;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.inject.Inject;
import javax.swing.*;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.*;
import net.runelite.client.game.ChatIconManager;
import net.runelite.client.game.ItemManager;
import net.runelite.client.input.KeyManager;
import net.runelite.client.plugins.*;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayMenuEntry;
import net.runelite.client.ui.overlay.infobox.*;
import net.runelite.client.util.*;
import okhttp3.OkHttpClient;

/**
 * Anvil Reel: scene replays, live and OBS clips, apart from the Anvil plugin (its own sign-in, push
 * socket and HTTP client; nothing shared with any other plugin).
 *
 * Signed in, every setting comes from the site (GET /api/reel/config) and Reel only reports what
 * happened (POST /api/plugin/event): the site answers which clips to save and when, and sends orders of
 * its own over the push socket. Not signed in, Reel sends nothing to Anvil: OBS clips of the moments
 * ticked in its settings go to the player's own Discord webhook, and those moments' replays (or, with
 * Record replays, everything) are kept on this PC, uploaded only when the player presses Upload once signed in.
 */
@Slf4j
@PluginDescriptor(name = "Anvil Reel", description = "Replays, clips and live for Anvil: players, streamers and clans", tags = {"anvil", "replay", "clips", "obs", "live", "stream", "clan", "tracking"}, internalName = "anvil-reel")
public class ReelPlugin extends Plugin {
	/** A clip not signed in: OBS saves this long after the moment (the buffer then holds the seconds before and after). */
	static final long LOCAL_AFTER_MS = 4_000;

	@Inject Client client;
	@Inject ClientThread clientThread;
	final LiveChat liveChat = new LiveChat();
	@Inject ReelConfig config;
	@Inject ConfigManager configManager;
	@Inject OkHttpClient okHttp;
	@Inject Gson gson;
	@Inject KeyManager keyManager;
	@Inject InfoBoxManager infoBoxes;
	@Inject ClientToolbar clientToolbar;
	@Inject ItemManager itemManager;
	@Inject ChatIconManager chatIcons;
	@Inject net.runelite.client.party.PartyService partyService;
	@Inject net.runelite.client.game.NpcUtil npcUtil;
	@Inject net.runelite.client.party.WSClient wsClient;
	@Inject net.runelite.client.ui.overlay.OverlayManager overlayManager;
	@Inject PluginManager pluginManager;

	/**
	 * The party's random nonce, sent only to the party (RuneLite's party relay) so each member's tape hashes the same
	 * value (SceneTape.nonce): the party id, from a passphrase people choose, never goes into a tape. Named in full: the
	 * party relay tells message types apart by their simple name.
	 */
	public static class AnvilReelPartyNonce extends net.runelite.client.party.messages.PartyMessage {
		String n;

		AnvilReelPartyNonce(String n) { this.n = n; }
	}

	@Subscribe
	public void onAnvilReelPartyNonce(AnvilReelPartyNonce m) { tape.adopt(m.n); }

	@Subscribe
	public void onPartyChanged(PartyChanged e) { tape.nonce = null; }

	/** Someone joined: they hear the nonce held (they keep the lowest they see). */
	@Subscribe
	public void onUserJoin(net.runelite.client.party.events.UserJoin e) { var n = tape.nonce; if (n != null && partyService.isInParty()) partyService.send(new AnvilReelPartyNonce(n)); }

	@Inject ScheduledExecutorService sharedExec;

	ScheduledExecutorService executor;
	ReelApi api;
	ObsClips obs;
	PushSocket sock;
	ReelPanel panel;
	NavigationButton nav;
	DeviceSignIn signing;
	final SceneTape tape = new SceneTape();
	final Moments moments = new Moments();
	/** The site's settings for this character (null: not signed in or not read yet). */
	volatile JsonObject me;
	/** The site's stable id for this person (/api/reel/config `owner`): null until it says, or from a site that doesn't. */
	volatile String siteOwner;
	volatile String rsn;
	volatile String status = "";
	/** Events waiting to go up, oldest first; a failure keeps them for the next try. */
	final List<JsonObject> outbox = new ArrayList<>();
	int fails;
	long nextSend, meAt;
	/** Not signed in: each clip's moment by its local token ("~n"). */
	final Map<String, JsonObject> local = Collections.synchronizedMap(new LinkedHashMap<String, JsonObject>() {
		@Override protected boolean removeEldestEntry(Map.Entry<String, JsonObject> e) { return size() > 64; }
	});
	final AtomicInteger localSeq = new AtomicInteger();
	/** Signed in: the clips saved for moments, by key (ours at once, the site's at saveAt). */
	final ClipOrders orders = new ClipOrders();
	String lastTarget;
	long targetAt;
	/** Not signed in: recordings kept on this PC (LocalTapes), and what the panel says of them. */
	volatile LocalTapes pending;
	/** Reel's OBS clips (LocalClips). */
	volatile LocalClips kept;
	/** full: the site said its storage is full (507): uploads wait, said once until it takes one again. */
	volatile boolean localOk = true, uploading, offered, full;
	/** Upload pressed this sign-in: what this PC kept signed out may go up too. askedN: how many the last ask was about. */
	volatile boolean consent, asking;
	volatile int askedN;
	/** Kept clips the site refused as another login's character: left for that login. */
	final Set<LocalClips.Clip> clipsNotOurs = ConcurrentHashMap.newKeySet();
	volatile long localBytes;
	/** Sessions whose character this login can't upload for (another person's): left for another sign-in. */
	final Set<Long> notOurs = ConcurrentHashMap.newKeySet();
	/** Between backlog uploads: 4 a minute, under the site's 6 (a live session shares them), slower when refused. */
	long upGap = 15_000;

	@Provides
	ReelConfig provideConfig(ConfigManager cm) { return cm.getConfig(ReelConfig.class); }

	static final long GB = 1024L * 1024L * 1024L;

	/**
	 * Once: the disk caps were MB and the smallest drop gp, too wide for RuneLite's number field with a unit. A saved
	 * old value moves to its new key (MB to the nearest GB, at least 1; gp to thousands) unless that key is already set,
	 * then the old key goes.
	 */
	static void migrateKeys(java.util.function.Function<String, String> get, java.util.function.BiConsumer<String, String> set, java.util.function.Consumer<String> unset) {
		String[][] moves = {{"clipCapMb", "clipCapGb", "1024"}, {"localCapMb", "localCapGb", "1024"}, {"minDropGp", "minDropK", "1000"}};
		for (var m : moves) {
			var old = get.apply(m[0]);
			if (old == null) continue;
			if (get.apply(m[1]) == null) {
				try {
					long v = Math.round(Long.parseLong(old.trim()) / Double.parseDouble(m[2]));
					set.accept(m[1], String.valueOf(m[2].equals("1024") ? Math.max(1, v) : Math.max(0, v)));
				} catch (NumberFormatException ignored) {
					// A broken old value: the new key keeps its default.
				}
			}
			unset.accept(m[0]);
		}
	}

	/** The sign-in token lives in a file in the plugin's folder, not in the shared settings. */
	Filepath tokenFile() throws IOException { return getPluginDirectory().join("token"); }

	/** The saved token; one still in the old settings key moves to the file first. */
	String loadToken() {
		try {
			var old = configManager.getConfiguration(ReelConfig.GROUP, "token");
			if (!empty(old)) {
				saveToken(old);
				configManager.unsetConfiguration(ReelConfig.GROUP, "token");
			}
			var f = tokenFile();
			if (!f.isFile()) return null;
			var t = new String(read(f), java.nio.charset.StandardCharsets.UTF_8).trim();
			return t.isEmpty() ? null : t;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	void saveToken(String t) throws IOException {
		var f = tokenFile();
		f.getParent().createDirectories();
		f.write(t.getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	void dropToken() {
		try {
			tokenFile().deleteIfExists();
		} catch (IOException | RuntimeException e) {
			log.debug("Anvil Reel", e);
		}
	}

	@Override
	protected void startUp() {
		ObsClips.warn = null;
		migrateKeys(k -> configManager.getConfiguration(ReelConfig.GROUP, k), (k, v) -> configManager.setConfiguration(ReelConfig.GROUP, k, v), k -> configManager.unsetConfiguration(ReelConfig.GROUP, k));
		executor = Executors.newSingleThreadScheduledExecutor();
		// The Live and Clips tabs load here, never behind an upload on the executor.
		browseExec = Executors.newFixedThreadPool(2, r -> {
			var t = new Thread(r, "anvil-reel-browse");
			t.setDaemon(true);
			return t;
		});
		api = new ReelApi(okHttp, gson);
		api.token = loadToken();
		panel = new ReelPanel(this);
		var lastTab = configManager.getConfiguration(ReelConfig.GROUP, "panelTab");
		SwingUtilities.invokeLater(() -> panel.tab(lastTab == null || !lastTab.matches("Me|Live|Clips") ? "Me" : lastTab));
		nav = NavigationButton.builder().tooltip("Anvil Reel").icon(ImageUtil.loadImageResource(getClass(), "icon.png")).priority(9).panel(panel).build();
		clientToolbar.addNavigation(nav);
		keyManager.registerKeyListener(clipKey);
		keyManager.registerKeyListener(brbKey);
		tape.price = itemManager::getItemPrice;
		tape.party = partyService;
		tape.dying = npcUtil::isDying;
		tape.overlays = () -> SceneTape.overlays(overlayManager, pluginManager::isPluginEnabled);
		wsClient.registerMessage(AnvilReelPartyNonce.class);
		// Before any chat is recorded.
		SceneTape.hw = SceneTape.hiderOn((g, k) -> configManager.getConfiguration(g, k));
		obs = new ObsClips(okHttp, (p, t) -> executor.execute(() -> saved(p, t)));
		obs.say = this::warn;
		obs.mayAdd = config.obsAdd();
		configManager.unsetConfiguration(ReelConfig.GROUP, "obsRoots");
		try {
			var od = getPluginDirectory().join("obs");
			od.createDirectories();
			obs.obsDir = od;
		} catch (IOException e) {
			log.debug("Anvil Reel", e);
		}
		var mv = configManager.getConfiguration(ReelConfig.GROUP, "obsMove");
		obs.move = "yes".equals(mv) ? 1 : "no".equals(mv) ? 2 : 0;
		obs.askMove = () -> {
			obsMoveAsk = true;
			if (client.getGameState() == GameState.LOGIN_SCREEN) askObs();
		};
		obs.ask = () -> {
			obsAsk = configManager.getConfiguration(ReelConfig.GROUP, "obsAddAsked") == null;
			if (client.getGameState() == GameState.LOGIN_SCREEN) askObs();
		};
		try {
			pending = new LocalTapes(getPluginDirectory().join("pending"), config.localCapGb() * GB);
			kept = new LocalClips(getPluginDirectory().join("clips"), gson, config.clipCapGb() * GB, config.clipKeep());
			kept.obs = obs.obsDir;
		} catch (IOException e) {
			pending = null;
		}
		sock = new PushSocket(api, executor, m -> executor.execute(() -> pushed(m)));
		// What a crash left half written goes; past 14 days or over the cap, the oldest. Signed in with some held: asked once.
		executor.execute(() -> {
			var p = pending;
			if (p == null) return;
			p.evict(now());
			localChanged(p);
			var k = kept;
			if (k != null) k.evict(now(), this::agedOut);
			if (signedIn()) executor.schedule(this::offerPending, 5, SECONDS);
		});
		executor.scheduleWithFixedDelay(() -> safely(this::obsTick), 2, 5, SECONDS);
		executor.scheduleWithFixedDelay(() -> safely(this::send), 1, 1, SECONDS);
		// While live: your stream's address and who's watching, for the panel.
		executor.scheduleWithFixedDelay(() -> safely(this::myLive), 5, 30, SECONDS);
		// A paused live stream's beat (logged out: no game ticks come).
		executor.scheduleWithFixedDelay(() -> safely(() -> clientThread.invoke(() -> liveBeat(now()))), 1, 1, SECONDS);
		show();
	}

	@Override
	protected void shutDown() {
		wsClient.unregisterMessage(AnvilReelPartyNonce.class);
		tape.nonce = null;
		keyManager.unregisterKeyListener(clipKey);
		keyManager.unregisterKeyListener(brbKey);
		clientToolbar.removeNavigation(nav);
		if (signing != null) signing.cancel();
		infoBoxes.removeIf(b -> b == recBox || b == liveBox);
		recBox = liveBox = null;
		// Live (paused or not): its last batch, so viewers see it end now, not when the site stops hearing from it.
		liveCut(null);
		recAt = liveAt = 0;
		sock.want(false);
		obs.restore();
		obs.close();
		executor.shutdownNow();
		browseExec.shutdownNow();
		ObsClips.warn = null;
		SceneTape.hw = false;
		SwingUtilities.invokeLater(() -> panel.liveSince(0));
		tape.clear();
		me = null;
	}

	@Subscribe
	void onClientShutdown(ClientShutdown e) {
		// Live: its last batch goes before the client closes (shutDown doesn't run then).
		if (living()) {
			var gone = new CompletableFuture<Void>();
			liveCut(() -> gone.complete(null));
			e.waitFor(gone);
		}
		// OBS: the player's folder back and the buffers Reel started stopped (shutDown doesn't run when the client closes).
		var ws = obs == null ? null : obs.ws;
		if (ws == null) return;
		obs.restore();
		var sent = new CompletableFuture<Void>();
		long end = now() + 1_500;
		Runnable[] check = {null};
		check[0] = () -> {
			if (ws.queueSize() == 0 || now() > end) sent.complete(null);
			else sharedExec.schedule(check[0], 50, MILLISECONDS);
		};
		sharedExec.execute(check[0]);
		e.waitFor(sent);
	}

	@Subscribe
	void onConfigChanged(ConfigChanged e) {
		// World Hider switched (or RuneLite's plugin list changed): known at once, and the settings read again.
		if ("runelite".equals(e.getGroup()) || "worldhider".equals(e.getGroup())) {
			SceneTape.hw = SceneTape.hiderOn((g, k) -> configManager.getConfiguration(g, k));
			tape.rlc = null;
		}
		// A recorded plugin's setting changed: read again, so the replay follows it from this tick.
		if (SceneTape.GROUP_NAMES.contains(e.getGroup())) tape.rlc = null;
		if (!ReelConfig.GROUP.equals(e.getGroup())) return;
		if (e.getKey().startsWith("obs")) {
			obs.mayAdd = config.obsAdd();
			obs.close();
		}
		var k = kept;
		if (k != null && ("clipCapGb".equals(e.getKey()) || "clipKeep".equals(e.getKey()))) {
			k.capBytes = config.clipCapGb() * GB;
			k.maxEntries = config.clipKeep();
			executor.execute(() -> k.evict(now(), this::agedOut));
		}
		if ("localCapGb".equals(e.getKey()) && pending != null) {
			pending.capBytes = config.localCapGb() * GB;
			var p = pending;
			executor.execute(() -> {
				p.evict(now());
				localChanged(p);
			});
		}
		if ("webhook".equals(e.getKey()) && !empty(config.webhook()) && !ReelApi.webhookOk(config.webhook())) warn(msg("hook.bad"));
	}

	// ---- Sign-in, the site's settings, the push socket ----

	boolean signedIn() { return api != null && api.signedIn(); }

	void signInOrOut() {
		if (signedIn()) {
			executor.execute(() -> {
				api.signOut();
				forget();
			});
			return;
		}
		if (signing != null) signing.cancel();
		signing = new DeviceSignIn(api, executor);
		signing.run(s -> {
			status = s;
			show();
		}, t -> {
			signing = null;
			if (t == null) return;
			api.token = t;
			siteOwner = null;
			try {
				saveToken(t);
			} catch (IOException | RuntimeException e) {
				warn("Couldn't keep your sign-in on this PC: you'll sign in again next time.");
			}
			fetchMe();
			offered = consent = false;
			notOurs.clear();
			clipsNotOurs.clear();
			offerPending();
		});
	}

	/** Signed out (or the site refused the token): nothing recorded or sent from here on. */
	void forget() {
		api.token = null;
		siteOwner = null;
		dropToken();
		me = null;
		letGo(orders.unansweredAll());
		synchronized (outbox) { outbox.clear(); }
		sock.want(false);
		offered = consent = false;
		var pn = panel;
		if (pn != null) pn.ask(null);
		status = "Signed out.";
		show();
	}

	/** Executor: the site's settings for this character; refused means signed out. */
	void fetchMe() {
		if (!signedIn() || empty(api.rsn)) return;
		meAt = now();
		try {
			var a = api.call(api.req("/api/reel/config").get().build());
			int code = (int) a[0];
			if (code == 401) {
				forget();
				return;
			}
			if (code != 200 || a[1] == null) return;
			var c = (JsonObject) a[1];
			boolean wasShut = closed();
			me = c;
			chatKinds(c);
			tip(c);
			look = obj(c, "look");
			siteOwner = ownerOf(c);
			api.pushHost = empty(str(c, "pushHost")) ? null : str(c, "pushHost");
			boolean shut = shut(c);
			sock.want(bool(c, "mine") && !shut);
			if (shut) uploading = false;
			// Open again: what this PC kept meanwhile is offered once more. Never before the site has said.
			if (wasShut && !shut) offered = false;
			if (!shut) executor.schedule(this::offerPending, 2, SECONDS);
			status = shut ? "Signed in. Recording isn't open yet. Anvil is still finishing it" + (config.localRecord() ? "; replays still save on this PC." : ".")
				: !bool(c, "mine") ? "Signed in. This character isn't on your Anvil account, so Reel records nothing for it."
				: !bool(c, "replays") ? "Signed in. Turn Clips on in your Anvil settings (Posts and alerts, Clips) to record and clip." : "Signed in. Settings come from your Anvil settings.";
		} catch (IOException e) {
			// Next try in a minute (see obsTick).
		}
		show();
	}

	/**
	 * Executor: the chat kinds shown on live and in recordings, as the site says (`chat`); a site from before
	 * them: a public stream's defaults (clan chat on a clan or link one). The old "Clan chat on public live"
	 * switch, on, is sent to the site once (its clan switch on live follows) and then cleared.
	 */
	void chatKinds(JsonObject c) {
		boolean oldClan = "true".equals(configManager.getConfiguration(ReelConfig.GROUP, "liveClanChat"));
		var ch = c.has("chat") && c.get("chat").isJsonObject() ? c.getAsJsonObject("chat") : null;
		if (ch != null && ch.has("live") && ch.has("rec")) {
			tape.liveKinds = kinds(ch.get("live"));
			tape.recKinds = kinds(ch.get("rec"));
		} else {
			var live = new java.util.HashSet<>(SceneTape.LIVE_DEFAULT);
			if (!livePublic()) live.add("clan");
			tape.liveKinds = Set.copyOf(live);
			tape.recKinds = SceneTape.REC_DEFAULT;
		}
		if (!oldClan || !bool(c, "mine")) return;
		if (ch == null) {
			var live = new java.util.HashSet<>(tape.liveKinds);
			live.add("clan");
			tape.liveKinds = Set.copyOf(live);
		} else if (api.liveClanChat()) {
			configManager.unsetConfiguration(ReelConfig.GROUP, "liveClanChat");
			fetchMe();
		}
	}

	static Set<String> kinds(com.google.gson.JsonElement e) {
		var out = new java.util.HashSet<String>();
		if (e != null && e.isJsonArray()) for (var x : e.getAsJsonArray()) if (x.isJsonPrimitive()) out.add(x.getAsString());
		return Set.copyOf(out);
	}

	/** A push message: this character's clip orders, or settings moved. */
	void pushed(JsonObject m) {
		switch (str(m, "t")) {
			case "clips":
				clips(m);
				break;
			case "me":
			case "look":
				fetchMe();
				break;
			case "endLive":
				liveSet(false);
				tell("staff".equals(str(m, "by")) ? "Anvil staff ended your live stream." : "You ended your live stream on Anvil.");
				break;
			case "liveChat":
				if (living() && config.liveChatInGame() && m.get("lines") instanceof JsonArray) {
					for (var e : m.getAsJsonArray("lines")) {
						if (!e.isJsonArray() || e.getAsJsonArray().size() < 3) continue;
						var a = e.getAsJsonArray();
						try {
							liveChat.add(a.get(0).getAsString(), a.get(1).getAsString(), a.get(2).getAsLong(), System.currentTimeMillis());
						} catch (RuntimeException ignored) {
							// Not a line.
						}
					}
				}
				break;
			case "hello":
				if (signedIn() && me != null && bool(me, "obs")) catchUp();
				break;
			default:
		}
	}

	// ---- Moments: what happened, then the clips ----

	/**
	 * After Chat Filter (priority 0) has had its say on a line the chat box draws: the line recorded as it shows (censored, or gone).
	 * Then, after ChatMessageManager (priority 0) has coloured it: the line as drawn, with RuneLite's colours (a highlighted game
	 * message's red, the chat colour settings').
	 */
	@Subscribe(priority = -10)
	void onScriptCallbackEvent(ScriptCallbackEvent e) {
		if ("colorChatMessage".equals(e.getEventName())) {
			int n = client.getIntStackSize();
			int m = client.getObjectStackSize();
			Object[] os = client.getObjectStack();
			if (n >= 1 && m >= 1 && os[m - 1] instanceof String) {
				int id = client.getIntStack()[n - 1];
				// The name as drawn: with the rank icon Chat Channels gives a clan or friends chat line by now.
				var node = client.getMessages().get(id);
				tape.coloured(id, (String) os[m - 1], node == null ? null : node.getName());
			}
			return;
		}
		if (!"chatFilterCheck".equals(e.getEventName())) return;
		int[] is = client.getIntStack();
		int n = client.getIntStackSize();
		Object[] os = client.getObjectStack();
		int m = client.getObjectStackSize();
		if (n < 3 || m < 1 || !(os[m - 1] instanceof String)) return;
		tape.shown(is[n - 1], (String) os[m - 1], is[n - 3] == 0);
	}

	/**
	 * The channel a line came in on. A clan notice with none (Chat Channels' "Gym Main has left." is added with no sender)
	 * still shows "[My Clan]" before it in the chat box: the clan's (or guest clan's) name, as the client writes it.
	 */
	String sender(ChatMessage e) {
		var s = e.getSender();
		if (s != null && !s.isEmpty()) return s;
		var ch = e.getType() == ChatMessageType.CLAN_MESSAGE ? client.getClanChannel() : e.getType() == ChatMessageType.CLAN_GUEST_MESSAGE ? client.getGuestClanChannel() : null;
		return ch == null ? s : ch.getName();
	}

	/**
	 * The clan rank icon the chat box draws before a clan (or guest clan) chat line's sender: the game draws it as a graphic of
	 * its own, not in the name's text, so it is sent as RuneLite numbers its clan title icons ("<img=n>"); null when unknown.
	 */
	String rankIcon(ChatMessage e) {
		boolean clan = e.getType() == ChatMessageType.CLAN_CHAT, guest = e.getType() == ChatMessageType.CLAN_GUEST_CHAT;
		if (!clan && !guest || e.getName() == null) return null;
		var ch = clan ? client.getClanChannel() : client.getGuestClanChannel();
		var set = clan ? client.getClanSettings() : client.getGuestClanSettings();
		var m = ch == null ? null : ch.findMember(Text.removeTags(e.getName()).replace('\u00a0', ' '));
		var title = m == null || m.getRank() == null || set == null ? null : set.titleForRank(m.getRank());
		int n = title == null ? -1 : chatIcons.getIconNumber(title);
		return n < 0 ? null : "<img=" + n + ">";
	}

	@Subscribe
	void onChatMessage(ChatMessage e) {
		var plain = Text.removeTags(e.getMessage());
		if (recorderOn()) tape.chat(e.getType(), SceneTape.name(e.getName()), e.getMessage(), e.getMessageNode() == null ? -1 : e.getMessageNode().getId(), sender(e), rankIcon(e));
		// Kept while not recording too: a recording or stream started later still knows when CoX QoL's timer began.
		// Private messages never move it (the plugin reads them too, but whether one was said isn't sent).
		if (e.getType() != ChatMessageType.PRIVATECHAT && e.getType() != ChatMessageType.MODPRIVATECHAT && e.getType() != ChatMessageType.PRIVATECHATOUT) tape.coxTimer(e.getMessageNode() == null ? e.getMessage() : e.getMessageNode().getValue());
		switch (e.getType()) {
			case GAMEMESSAGE:
			case SPAM:
			case MESBOX:
				moments.chat(plain, raidHere(), now());
				break;
			default:
		}
	}

	/** RuneLite's loot tracker: a Wilderness loot key opened at the Loot Chest (never LMS's throwaway loot). */
	@Subscribe
	void onLootReceived(net.runelite.client.plugins.loottracker.LootReceived e) {
		if (!Moments.isLootKey(e.getName()) || client.getVarbitValue(VarbitID.BR_INGAME) == 1) return;
		long gp = 0;
		for (var i : e.getItems()) gp += (long) itemManager.getItemPrice(i.getId()) * i.getQuantity();
		moments.lootKey(gp, now());
	}

	@Subscribe
	void onActorDeath(ActorDeath e) {
		if (e.getActor() == client.getLocalPlayer()) moments.death(raidHere(), now());
		else if (e.getActor() instanceof Player) {
			var wv = client.getTopLevelWorldView();
			var at = client.getLocalPlayer() == null ? null : client.getLocalPlayer().getWorldLocation();
			boolean dangerous = Moments.dangerousPvp(client.getVarbitValue(VarbitID.INSIDE_WILDERNESS) == 1, client.getWorldType(),
				client.getVarbitValue(VarbitID.BR_INGAME) == 1 || wv != null && wv.isInstance(), at == null ? -1 : at.getRegionID());
			moments.playerDied(Text.removeTags(e.getActor().getName()), dangerous, now());
		}
		if (recorderOn()) tape.died(e.getActor());
	}

	@Subscribe
	void onPostAnimation(PostAnimation e) { if (e.getAnimation() != null) tape.madeAnimation(e.getAnimation().getId()); }

	@Subscribe
	void onInteractingChanged(InteractingChanged e) {
		var me = client.getLocalPlayer();
		if (me == null) return;
		if (e.getTarget() == me && e.getSource() != null) moments.targeted(Text.removeTags(e.getSource().getName()), now());
		if (e.getSource() == me && e.getTarget() != null) {
			lastTarget = Text.removeTags(e.getTarget().getName());
			targetAt = now();
		}
	}

	@Subscribe
	void onItemContainerChanged(ItemContainerChanged e) {
		int id = e.getContainerId();
		var raid = id == InventoryID.RAIDS_REWARDS ? "cox" : id == InventoryID.TOB_CHESTS ? "tob" : id == InventoryID.TOA_CHESTS ? "toa" : null;
		if (raid == null) return;
		var ids = Arrays.stream(e.getItemContainer().getItems()).mapToInt(Item::getId).filter(i -> i > 0).toArray();
		moments.chest(raid, ids, i -> itemManager.getItemComposition(i).getName(), now());
	}

	/** Client thread, every tick: finished moments placed and queued (signed in) or clipped (not). */
	void moments() {
		var evs = moments.flush(now());
		if (evs.isEmpty()) return;
		var lp = client.getLocalPlayer();
		var at = lp == null ? null : lp.getWorldLocation();
		for (var e : evs) {
			if (at != null) e.addProperty("region", at.getRegionID());
			if (!e.has("raid") && raidHere() != null) e.addProperty("raid", raidHere());
			if (signedIn()) {
				var m = me;
				if (m != null && bool(m, "mine")) {
					if (bool(m, "obs") && ClipOrders.saveNow(e, kinds(m), ReelConfig.minDropGp(config)) && orders.mine(str(e, "key"), e)) {
						var key = str(e, "key");
						sharedExec.execute(() -> { if (!tape.hid()) obs.save("=" + key); });
					}
					synchronized (outbox) {
						if (outbox.size() < 200) outbox.add(e);
					}
				}
			} else if (Moments.clipLocally(e, config)) localClip(e, LOCAL_AFTER_MS);
		}
		nextSend = Math.min(nextSend, now() + 300);
	}

	/** Executor, each second: what's queued goes up, 25 at most a time; a network failure backs off. */
	void send() {
		if (!signedIn() || now() < nextSend) return;
		JsonArray batch = new JsonArray();
		List<JsonObject> took;
		synchronized (outbox) {
			took = new ArrayList<>(outbox.subList(0, Math.min(25, outbox.size())));
		}
		if (took.isEmpty()) {
			nextSend = now() + 1_000;
			if (now() - meAt > 300_000 || me == null && now() - meAt > 60_000) fetchMe();
			return;
		}
		took.forEach(batch::add);
		try {
			var a = api.events(batch);
			int code = (int) a[0];
			if (code >= 500 || code == 429) throw new IOException("busy " + code);
			synchronized (outbox) { outbox.removeAll(took); }
			fails = 0;
			nextSend = now();
			// Given up on without an answer: our clips for them go to the backlog, like signed-out ones.
			if (code != 200 || a[1] == null) letGo(orders.unanswered(took.stream().map(x -> str(x, "key")).collect(java.util.stream.Collectors.toList())));
			if (code == 401) forget();
			else if (code == 200 && a[1] != null) {
				var r = (JsonObject) a[1];
				clips(r);
				// Ours the site ordered nothing for: not wanted.
				var ordered = new HashSet<String>();
				for (var n : List.of("clips", "replays")) for (var el : arr(r, n)) if (el.isJsonObject()) ordered.add(str(el.getAsJsonObject(), "key"));
				var k = kept;
				for (var c : orders.answered(took.stream().map(x -> str(x, "key")).collect(java.util.stream.Collectors.toList()), ordered)) if (k != null) k.forget(c);
			}
		} catch (IOException e) {
			nextSend = now() + backoffMs(++fails, 2_000, 120_000, Math.random());
		}
	}

	/** Clips the site ordered (the event reply's, or pushed for a moment another plugin reported): saved at saveAt; each scene replay a tick after. */
	void clips(JsonObject o) {
		var all = new JsonArray();
		all.addAll(arr(o, "clips"));
		all.addAll(arr(o, "replays"));
		for (var el : all) {
			if (!el.isJsonObject()) continue;
			var c = el.getAsJsonObject();
			var tk = c.get("token");
			var ob = tk != null;
			var t = ob && !tk.isJsonNull() ? tk.getAsString() : null;
			if (ob && t == null) warn(msg("clipNowhere"));
			var what = str(c, "label");
			long at = c.has("saveAt") ? c.get("saveAt").getAsLong() : now();
			var key = str(c, "key");
			var act = ob ? orders.order(key, t, t == null, c.has("at") ? c.get("at").getAsLong() : 0, now(), config.orderExpirySec() * 1000L) : ClipOrders.Act.NONE;
			if (act == ClipOrders.Act.SAVE) {
				if (t != null && !what.isEmpty()) tell("Clipping: " + Text.removeTags(what));
				// RuneLite's shared scheduler: the save is one socket message and must land on time, never behind an upload.
				sharedExec.schedule(() -> { if (running() && !tape.hid()) obs.save("=" + key); }, Math.max(0, at - now()), MILLISECONDS);
			} else if (act == ClipOrders.Act.UPLOAD) executor.execute(() -> upload(key));
			var rp = str(c, "replay");
			// Its poster: this frame, only while it is still the moment (a late or missed order takes none).
			if (!rp.isEmpty() && now() - (c.has("at") ? c.get("at").getAsLong() : 0) < 15_000) poster(rp);
			long back = c.has("back") ? Math.min(c.get("back").getAsLong(), 55_000) : 30_000;
			if (!rp.isEmpty()) sharedExec.schedule(() -> { if (running()) executor.execute(() -> postReplay(rp, at - back, at, true)); }, Math.max(0, at - now()) + 700, MILLISECONDS);
		}
	}

	/** Between startUp and shutDown: a late callback from RuneLite's shared scheduler does nothing after it. */
	boolean running() {
		var ex = executor;
		return ex != null && !ex.isShutdown();
	}

	@Inject net.runelite.client.ui.DrawManager drawManager;

	/**
	 * A clip's poster (PosterShot): the next frame, once, its plan made in the frame's own listener (client thread),
	 * cut and encoded on the executor, checked again, then sent under the clip's replay token.
	 */
	void poster(String token) {
		clientThread.invokeLater(() -> {
			if (PosterShot.plan(client, tape.hid()) != null) drawManager.requestNextFrameListener(img -> {
				var p = PosterShot.plan(client, tape.hid());
				var ex = executor;
				if (p != null && ex != null && !ex.isShutdown()) try {
					ex.execute(() -> {
						try {
							var j = PosterShot.jpeg(img, p);
							if (j != null && PosterShot.stillOk(tape.hid())) api.call(api.req("/api/plugin/replay/poster").header("X-Replay-Token", token).post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("image/jpeg"), j)).build());
						} catch (IOException | RuntimeException e) { }
					});
				} catch (java.util.concurrent.RejectedExecutionException e) {
					// Shut down meanwhile: no poster.
				}
			});
		});
	}

	/** Not signed in: OBS saves after {@code afterMs}, and the clip goes to the player's webhook with this caption. */
	void localClip(JsonObject e, long afterMs) {
		// Its replay on this PC too, unless everything is being recorded here already.
		if (!(recAt != 0 && recLocal)) {
			try {
				win.add(java.time.Instant.parse(str(e, "at")).toEpochMilli());
			} catch (RuntimeException x) {
				win.add(now());
			}
		}
		var t = "~" + localSeq.incrementAndGet();
		local.put(t, e);
		sharedExec.schedule(() -> {
			if (running() && !tape.hid()) obs.save(t);
			else local.remove(t);
		}, afterMs, MILLISECONDS);
	}

	/**
	 * Executor: OBS saved a clip under {@code token}. Reel's from now on (LocalClips: moved into Reel's
	 * folder unless the player keeps clips in OBS's). Signed in, to the site; a local token, to the
	 * player's webhook if they set one, and kept to upload once they sign in.
	 */
	void saved(String path, String token) {
		if (token == null) return;
		// The setup's test: where it landed, and whether Reel can use that folder. Never kept or sent.
		if ("?test".equals(token)) {
			var ok = obs.clip(config.obsHost(), path) != null;
			tested = path + (ok ? "" : " (a folder Reel can't use: see the last step)");
			tell(ok ? "Test clip saved: " + path : "Test clip saved, but in a folder Reel can't use: " + path);
			return;
		}
		var root = obs.clip(config.obsHost(), path);
		var k = kept;
		if (root == null || k == null) {
			warn(msg("clip.unreadable"));
			return;
		}
		if (token.startsWith("=")) {
			var key = token.substring(1);
			var ev = orders.event(key);
			var c = k.add(root, config.keepClips(), ev, ev == null ? null : Moments.caption(rsn, ev), false, now());
			c.held = true;
			c.owner = anvilId();
			c.rsn = rsn;
			c.hash = api.accountHash;
			switch (orders.saved(key, c)) {
				case DROP: k.forget(c); break;
				case UPLOAD: upload(key); break;
				case BACKLOG: letGo(List.of(c)); break;
				default:
			}
			return;
		}
		var e = local.remove(token);
		var c = k.add(root, config.keepClips(), e, e == null ? null : Moments.caption(rsn, e), false, now());
		c.rsn = rsn;
		c.hash = api.accountHash;
		var f = k.file(c);
		if (f == null) {
			warn(msg("clip.unreadable"));
			return;
		}
		if (e != null) {
			if (!ReelApi.webhookOk(config.webhook())) {
				tell(msg("clipLater"));
				return;
			}
			// Over Discord's limit: the caption alone, with what to change.
			byte[] bytes = c.bytes > ReelApi.WEBHOOK_MAX_BYTES ? null : read(f);
			try {
				int code = api.postWebhook(config.webhook(), c.caption, f.getFileName(), bytes, "The video was too big for Discord: lower your OBS bitrate (Settings, Output) to fit clips under 10 MB.");
				tell(code / 100 == 2 ? msg(bytes == null ? "hook.big" : "hook.posted") : msg("hook.failed", code));
			} catch (IOException x) {
				warn(msg("hook.failed", "offline"));
			}
			return;
		}
	}

	/** Executor: a saved moment's clip up under the site's token for it (the newest: a catch-up issues a new one). */
	void upload(String key) {
		var k = kept;
		var c = orders.clip(key);
		var token = orders.token(key);
		if (k == null || c == null || token == null || c.uploaded) return;
		var f = k.file(c);
		var bytes = c.bytes > 30 << 20 ? null : read(f);
		if (bytes == null) {
			warn(msg(c.bytes > 30 << 20 ? "clip.413" : "clip.unreadable"));
			return;
		}
		for (int i = 0; i < 2; i++) try {
			int code = ClipOrders.send(token, () -> orders.token(key), t -> api.postClip(f.getFileName(), bytes, t));
			if (code / 100 == 2 || code == 413) k.uploaded(c);
			// Its token is gone with no newer one: the backlog asks again, never marked uploaded.
			else letGo(List.of(c));
			// Recording closed on Anvil meanwhile: the clip stays on this PC, nothing said.
			if (code == 409) return;
			tell(msg(Set.of(200, 201, 204, 410, 413, 503, 507).contains(code) ? "clip." + code : "clip.other", code));
			return;
		} catch (IOException x) {
			if (i == 1) {
				warn(msg("clip.offline"));
				letGo(List.of(c));
			}
		}
	}

	/** Clips whose moment the site never answered: into the backlog list, offered and uploaded like signed-out ones. */
	void letGo(List<LocalClips.Clip> cs) {
		var k = kept;
		if (k == null || cs.isEmpty()) return;
		synchronized (k) {
			for (var c : cs) c.held = false;
			k.save();
		}
	}

	/** The site's clip kinds for this person. */
	static Set<String> kinds(JsonObject m) {
		var out = new HashSet<String>();
		for (var el : arr(m, "kinds")) if (el.isJsonPrimitive()) out.add(el.getAsString());
		return out;
	}

	/** Executor: back on the push socket, the orders it may have missed (saved ones are only given their new token). */
	void catchUp() {
		var r = api.missedClips(config.orderExpirySec() * 1000L);
		if (r != null) clips(r);
	}

	/** A clip waiting for upload that turned 14 days old. */
	void agedOut(LocalClips.Clip c) { tell("A clip from " + java.time.LocalDate.ofEpochDay(c.at / 86_400_000L) + " was never uploaded and is now over 14 days old, so it's no longer kept for upload."); }

	static byte[] read(Filepath f) {
		if (f == null) return null;
		try (var in = f.openInputStream()) {
			return in.readAllBytes();
		} catch (Exception e) {
			return null;
		}
	}

	/** Clip now: signed in, a 'clip' event the site always clips while Clips is on; not signed in, straight to the webhook. */
	final HotkeyListener clipKey = new HotkeyListener(() -> config.clipKey()) {
		@Override
		public void hotkeyPressed() {
			clientThread.invoke(() -> {
				var now = now();
				var foe = lastTarget != null && now - targetAt <= 30_000 ? lastTarget : null;
				if (!signedIn()) {
					var ev = obj("kind", "clip", "key", "k" + now, "at", java.time.Instant.ofEpochMilli(now).toString());
					localClip(ev, 0);
					tell("Clipping...");
					return;
				}
				var m = me;
				if (m == null || !bool(m, "replays")) {
					warn(msg("clip.off"));
					return;
				}
				var e = moments.ev("clip", now, "npc", foe, "raid", raidHere());
				synchronized (outbox) { outbox.add(e); }
				nextSend = now;
				tell("Clipping...");
			});
		}
	};

	// ---- OBS ----

	/** Executor, every 5 s: OBS connected while there is something to clip into. */
	void obsTick() {
		var m = me;
		// Not signed in: once the player set up OBS (a password) or a webhook.
		boolean on = signedIn() ? m != null && bool(m, "obs") : ReelApi.webhookOk(config.webhook()) || !empty(config.obsPassword());
		boolean per = signedIn() ? m != null && bool(m, "perWindow") : config.obsPerWindow();
		// Setting up (the card's buttons, the password): connected whatever the clips switches say, so each step can tick.
		obs.tick(on || now() < setupUntil, per, rsn, config.obsHost(), config.obsPort(), config.obsPassword());
		var s = obs.state;
		var b = ObsSetup.broke(obsWas, s);
		if (b != null && on) warn(b);
		if (s != obsWas || obs.bufferSec != obsSec || now() - obsSent > 60_000) {
			obsWas = s;
			obsSec = obs.bufferSec;
			obsSent = now();
			if (signedIn()) safely(() -> api.obsStatus(s.wire, obsSec));
		}
		var p = panel;
		if (p != null) p.setup(s, obsSec, tested);
		show();
	}

	ObsSetup.State obsWas = ObsSetup.State.UNREACHABLE;
	int obsSec;
	long obsSent;
	/** The setup card was used: keep OBS connected (10 minutes) so its steps tick. The last test clip's file. */
	volatile long setupUntil;
	volatile String tested;

	/** The card's password field: kept in Reel's settings (secret), and OBS tried again. */
	void obsPassword(String pw) {
		setupUntil = now() + 600_000;
		configManager.setConfiguration(ReelConfig.GROUP, "obsPassword", pw.trim());
		executor.execute(this::obsTick);
	}

	/** "Let Reel set it up": asked first (the same yes as Source Record's), then the replay buffer in OBS. */
	void obsSetUp() {
		setupUntil = now() + 600_000;
		SwingUtilities.invokeLater(() -> {
			if (!config.obsAdd() && JOptionPane.showConfirmDialog(panel, "Anvil Reel will turn on OBS's instant replay (OBS keeps the last " + ObsSetup.bufferFor(30) + " seconds so a clip can be saved after it happens)."
				+ " On Windows, if OBS isn't showing this game yet, it also adds a scene called 'Anvil clips' that captures this window."
				+ "\n\nYour other scenes stay as they are. You can turn this off any time in Reel's settings ('Let Reel set up OBS for me').\n\nLet Anvil Reel set this up?",
				"Anvil Reel", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) != JOptionPane.YES_OPTION) return;
			configManager.setConfiguration(ReelConfig.GROUP, "obsAddAsked", "1");
			configManager.setConfiguration(ReelConfig.GROUP, "obsAdd", true);
			obs.mayAdd = true;
			executor.execute(() -> {
				if (!obs.setUp(ObsSetup.bufferFor(30))) warn(ObsSetup.line(obs.state, 0));
				else tell("Turning on OBS's instant replay...");
			});
		});
	}

	/** "Save a test clip": OBS saves its buffer now; where the file landed shows on the card. */
	void obsTest() {
		setupUntil = now() + 600_000;
		executor.execute(() -> { if (!obs.test()) warn(ObsSetup.line(obs.state, 0)); });
	}

	/** The same steps on the site, ticking as Reel reports them (handy on a second screen). */
	/** Your live page on Anvil (the live list until the site says your stream's address). */
	volatile String liveUrl;
	ExecutorService browseExec;
	/** Where the player stands (a map region id, the real one inside instances); -1 not known. Live batches name it, never while hidden. */
	volatile int region = -1;

	/** The Live and Clips tabs' pages and stills, from the site. */
	ReelBrowse.Source browseSource() {
		return new ReelBrowse.Source() {
			public Object[] get(String path) throws IOException { return api.browse(path); }

			public byte[] image(String path) throws IOException { return api.image(path); }
		};
	}

	/** A page on Anvil (a site path). */
	void openSite(String path) {
		var p = ReelApi.sitePath(path);
		if (p != null) browse(ReelApi.site + p);
	}

	/** The only way a link is opened: it must be on the site itself. */
	static void browse(String url) { if (ReelApi.onSite(url)) LinkBrowser.browse(url); }

	void tabChosen(String t) { configManager.setConfiguration(ReelConfig.GROUP, "panelTab", t); }

	void tipHidden(String text) { configManager.setConfiguration(ReelConfig.GROUP, "tipHidden", text); }

	/** The site's Discover line, unless the person closed that one. */
	void tip(JsonObject c) {
		var t = c.get("tip") != null && c.get("tip").isJsonObject() ? c.getAsJsonObject("tip") : null;
		var text = t == null ? null : str(t, "text");
		var url = t == null ? null : str(t, "url");
		var shown = empty(text) || text.equals(configManager.getConfiguration(ReelConfig.GROUP, "tipHidden")) ? null : text;
		SwingUtilities.invokeLater(() -> panel.tip(shown, url));
	}

	/** Executor, while live: the stream's address and who's watching. */
	void myLive() {
		if (!living() || !signedIn()) return;
		var l = api.myLive();
		if (l == null) return;
		var u = ReelApi.sitePath(str(l, "url"));
		if (u != null) liveUrl = ReelApi.site + u;
		int n = l.has("viewers") && l.get("viewers").isJsonPrimitive() ? l.get("viewers").getAsInt() : 0;
		SwingUtilities.invokeLater(() -> panel.watching(n));
	}

	String liveUrl() { return liveUrl != null ? liveUrl : ReelApi.site + "/live"; }

	void openLive() { browse(liveUrl()); }

	void copyLive() {
		java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(liveUrl()), null);
		tell("Copied your live link.");
	}

	void obsSteps() {
		setupUntil = now() + 600_000;
		LinkBrowser.browse(ReelApi.CANONICAL_SITE + "/reel/obs");
	}

	volatile boolean obsAsk;
	/** OBS's replay buffer saves outside Reel's folder: asked once at the login screen whether to move it. */
	volatile boolean obsMoveAsk;

	/** At the login screen, never mid-game: may Reel add its filter (and a capture scene) to OBS? Asked once. */
	void askObs() {
		if (obsMoveAsk) {
			obsMoveAsk = false;
			SwingUtilities.invokeLater(() -> {
				var yes = JOptionPane.showConfirmDialog(panel, "Save OBS clips in Reel's folder?\n\nThis changes where OBS saves recordings, to:\n" + obs.dirStr() + "\n\nReel only takes clips from that folder.", "Anvil Reel", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
				configManager.setConfiguration(ReelConfig.GROUP, "obsMove", yes ? "yes" : "no");
				obs.move = yes ? 1 : 2;
				if (!yes) obsFolderTip();
			});
		}
		if (!obsAsk) return;
		obsAsk = false;
		SwingUtilities.invokeLater(() -> {
			var yes = JOptionPane.showConfirmDialog(panel, "For clips of this client only (you play more than one), Anvil Reel can add a Source Record filter in OBS to the source capturing it, and on Windows, when nothing captures it, a scene of its own with a window capture. It also turns on and starts OBS's replay buffer when it's off.\n\nYour other scenes are never touched, and you can turn this off any time (Anvil Reel settings, OBS, 'Let Reel set up OBS').\n\nLet Anvil Reel set this up?", "Anvil Reel", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
			configManager.setConfiguration(ReelConfig.GROUP, "obsAddAsked", "1");
			configManager.setConfiguration(ReelConfig.GROUP, "obsAdd", yes);
		});
	}

	/** The player said no: where to point OBS themselves (the path is copied too). */
	void obsFolderTip() {
		try {
			java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(obs.dirStr()), null);
		} catch (RuntimeException e) {
			// No clipboard: the path is in the line.
		}
		warn(msg("obsFolder", obs.dirStr()));
	}

	// ---- The scene recorder: session, live, clips' replays ----

	/** Record replays: everything kept on this PC, signed out or while Anvil's recording isn't open, until a write fails (a full disk). */
	boolean localOn() { return (!signedIn() || closed()) && config.localRecord() && localOk && pending != null; }

	/** The recorder runs signed in (tapeOn), recording on this PC (localOn), or signed out as the last minute in memory for moments (win). */
	boolean recorderOn() { return tapeOn() || localOn() || !signedIn() && pending != null; }

	/** Signed out: the moments' windows still to save on this PC (client thread). */
	final LocalTapes.Window win = new LocalTapes.Window();

	/** A moment window due: onto this PC as a recording of its own, waiting for Upload like any signed-out one. */
	void winSave(long now) {
		var w = win.due(now);
		if (w == null) return;
		var raid = raidHere();
		var who = rsn;
		var hash = api.accountHash;
		executor.execute(() -> saveLocal(w[0], 0, true, raid == null ? "" : raid, w[0], w[1], who, hash, null));
		// Once a moment's window, with its last part.
		if (win.to == 0) tell("Saved a replay of this moment on this PC.");
	}

	/** The recorder uploads only signed in, for this login's own character, with Clips on. */
	/** The site's recording module is closed for this person (`recording: false`; a site without the flag is open). */
	static boolean shut(JsonObject c) { return c != null && c.has("recording") && !bool(c, "recording"); }

	boolean closed() { return signedIn() && shut(me); }

	/** Live is public (the site's setting; unknown counts as public). */
	boolean livePublic() { var m = me; return m == null || !m.has("livePublic") || bool(m, "livePublic"); }

	boolean tapeOn() {
		var m = me;
		return signedIn() && m != null && bool(m, "mine") && bool(m, "replays") && !shut(m);
	}

	boolean loggedIn() { return client.getGameState() == GameState.LOGGED_IN; }

	@Subscribe
	void onGameTick(GameTick ev) {
		// Back from a logout or a hop while live: before this tick goes on the tape (another account's never joins the stream).
		if (liveOut != 0 && loggedIn()) liveBack("" + client.getAccountHash());
		var pl = client.getLocalPlayer();
		region = pl == null ? -1 : net.runelite.api.coords.WorldPoint.fromLocalInstance(client, pl.getLocalLocation()).getRegionID();
		if (!living() || !config.liveChatInGame()) liveChat.clear();
		else {
			var l = liveChat.next(System.currentTimeMillis());
			// Client-only: shown in this chat box, never sent; SceneTape skips it by LiveChat.MARK.
			if (l != null) client.addChatMessage(ChatMessageType.CONSOLE, "", LiveChat.shown(l, look, opaque()), null);
		}
		var lp = client.getLocalPlayer();
		var name = lp == null ? null : Text.sanitize(Objects.toString(lp.getName(), ""));
		if (!empty(name) && !name.equals(rsn)) {
			rsn = name;
			api.rsn = name;
			api.accountHash = "" + client.getAccountHash();
			// Another account: what it has kept is asked about afresh, Upload never carried over.
			offered = consent = false;
			me = null;
			sock.renew();
			executor.execute(this::fetchMe);
		}
		var on = recorderOn() && loggedIn();
		if (on) {
			// In a party with none yet: make one and tell the party (recording only, never for the moments-only minute, so a party never hears of Reel otherwise).
			if (tape.nonce == null && (tapeOn() || localOn()) && partyService.isInParty()) {
				var b = new byte[16];
				new java.security.SecureRandom().nextBytes(b);
				var n = new StringBuilder();
				for (var x : b) n.append(String.format("%02x", x));
				if (tape.adopt(n.toString())) partyService.send(new AnvilReelPartyNonce(tape.nonce));
			}
			tape.tick(client, configManager, infoBoxes, now());
		}
		// Signed in or out mid-session: that session ends, the next starts the other way.
		boolean local = localOn();
		if (recAt != 0 && recLocal != local) rec(false);
		rec(on && (local ? !localStopped : tapeOn() && recWanted()));
		// Paused (logged out, hopping): the pause beat keeps the stream, never a tick.
		if (liveOut == 0) live(tapeOn() && loggedIn() && liveWanted());
		recBox();
		moments();
		winSave(now());
		if (!on && liveOut == 0) tape.clear();
	}

	@Subscribe
	void onGameStateChanged(GameStateChanged e) {
		var gs = e.getGameState();
		tape.gameState(gs);
		if (gs == GameState.LOADING || gs == GameState.LOGIN_SCREEN) tape.loaded();
		// The map is in: what comes or goes from now on is the scene changing.
		if (gs == GameState.LOGGED_IN) tape.live = true;
		if (gs == GameState.LOGIN_SCREEN) {
			askObs();
			rec(false);
			winSave(Long.MAX_VALUE);
		}
		// Logged out or hopping while live: a pause, not the end (liveBeat keeps it, liveBack resumes it).
		if (gs == GameState.LOGIN_SCREEN || gs == GameState.CONNECTION_LOST) livePause(SceneTape.PAUSE_OUT, now());
		if (gs == GameState.HOPPING) livePause(SceneTape.PAUSE_HOP, now());
	}

	@Subscribe
	void onBeforeRender(BeforeRender e) {
		if (recorderOn() && loggedIn()) {
			tape.frame(client, now());
		}
	}

	@Subscribe void onProjectileMoved(ProjectileMoved e) { if (recorderOn()) tape.shot(e.getProjectile(), client.getLocalPlayer()); }
	@Subscribe void onGameObjectSpawned(GameObjectSpawned e) { loc(e.getGameObject(), e.getGameObject().getConfig()); tape.poh(e.getGameObject(), true); }
	@Subscribe void onGameObjectDespawned(GameObjectDespawned e) { tape.gone(e.getGameObject(), e.getGameObject().getConfig()); tape.poh(e.getGameObject(), false); }
	@Subscribe void onWallObjectSpawned(WallObjectSpawned e) { loc(e.getWallObject(), e.getWallObject().getConfig()); }
	@Subscribe void onWallObjectDespawned(WallObjectDespawned e) { tape.gone(e.getWallObject(), e.getWallObject().getConfig()); }
	@Subscribe void onDecorativeObjectSpawned(DecorativeObjectSpawned e) { loc(e.getDecorativeObject(), e.getDecorativeObject().getConfig()); tape.poh(e.getDecorativeObject(), true); }
	@Subscribe void onDecorativeObjectDespawned(DecorativeObjectDespawned e) { tape.gone(e.getDecorativeObject(), e.getDecorativeObject().getConfig()); tape.poh(e.getDecorativeObject(), false); }
	@Subscribe void onGroundObjectSpawned(GroundObjectSpawned e) { loc(e.getGroundObject(), e.getGroundObject().getConfig()); }
	@Subscribe void onGroundObjectDespawned(GroundObjectDespawned e) { tape.gone(e.getGroundObject(), e.getGroundObject().getConfig()); }
	@Subscribe void onItemSpawned(ItemSpawned e) { tape.item(e.getItem(), e.getTile().getWorldLocation(), true); }
	@Subscribe void onItemDespawned(ItemDespawned e) { tape.item(e.getItem(), null, false); }
	@Subscribe void onGraphicsObjectCreated(GraphicsObjectCreated e) { tape.gfx(e.getGraphicsObject(), client); }
	// Sounds are read after the other plugins (priority below their 0): one RuneLite's Music plugin muted is consumed by then, and goes
	// marked muted, so a replay played as the player heard it leaves it out.
	@Subscribe(priority = -1) void onSoundEffectPlayed(SoundEffectPlayed e) { tape.snd(e.getSoundId(), e.getDelay(), -1, -1, 0, e.isConsumed()); }

	@Subscribe(priority = -1)
	void onAreaSoundEffectPlayed(AreaSoundEffectPlayed e) {
		var wv = client.getTopLevelWorldView();
		if (wv != null) tape.snd(e.getSoundId(), e.getDelay(), (wv.getBaseX() + e.getSceneX() << 7) + 64, (wv.getBaseY() + e.getSceneY() << 7) + 64, e.getRange(), e.isConsumed());
	}

	@Subscribe
	void onHitsplatApplied(HitsplatApplied e) {
		var self = client.getLocalPlayer();
		if (e.getActor() == self) moments.hit(now());
		else if (e.getActor() instanceof Player && e.getHitsplat().isMine()) moments.hitPlayer(Text.removeTags(e.getActor().getName()), now());
		tape.hit(e.getActor(), e.getHitsplat(), self, client.getGameCycle());
	}

	@Subscribe
	void onMenuOptionClicked(MenuOptionClicked e) {
		var mp = client.getMouseCanvasPosition();
		// Only clicks in the world draw the client's cross: not the interface's, nor Cancel.
		if (recorderOn() && e.getMenuEntry().getWidget() == null && e.getMenuAction() != MenuAction.CANCEL) tape.click(e.getMenuAction() != MenuAction.WALK, mp.getX(), mp.getY(), now());
	}

	/** An object came; of a multiloc, the var picking its variant (SceneTape.vars), so a replay shows the same variant. */
	void loc(TileObject o, int cf) {
		tape.loc(o, cf);
		var d = client.getObjectDefinition(o.getId());
		int v;
		if (d.getImpostorIds() != null && (v = d.getVarbitId() >= 0 ? d.getVarbitId() : ~d.getVarPlayerId()) != 0) tape.vars.add(v);
	}

	/** The raid we're in ('cox', 'tob', 'toa'), or null. */
	String raidHere() {
		var wv = client.getTopLevelWorldView();
		if (wv == null || !wv.isInstance()) return null;
		if (client.getVarbitValue(VarbitID.TOA_CLIENT_PARTYSTATUS) > 0 || client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL) > 0) return "toa";
		if (client.getVarbitValue(VarbitID.RAIDS_CLIENT_INDUNGEON) == 1) return "cox";
		return client.getVarbitValue(VarbitID.TOB_CLIENT_PARTYSTATUS) > 0 ? "tob" : null;
	}

	/** Session recording: every 45 s what came since goes up as a chunk ("s<start>.<seq>.<last>.<raid>"); the site joins them. */
	long recAt, recTo;
	int recSeq;
	String recRaid;
	/** This session is kept on this PC (begun signed out, or while Anvil's recording was closed). */
	boolean recLocal;
	/** The Anvil sign-in a session kept on this PC was recorded under (null: signed out). */
	String recOwner;
	/** Stop pressed while recording on this PC: no recording here until Start. */
	volatile boolean localStopped;
	volatile Boolean recAsk;

	boolean recording() { return recAt != 0; }

	void rec(boolean on) {
		long t = now();
		if (on && recAt == 0) {
			recAt = recTo = t;
			recSeq = 0;
			recRaid = "";
			recLocal = localOn();
			recOwner = signedIn() ? anvilId() : null;
		}
		if (recAt == 0 || on && t - recTo < 45_000) return;
		var r = raidHere();
		if (r != null) recRaid = r;
		var tk = "s" + recAt + "." + recSeq++ + "." + (on ? 0 : 1) + "." + recRaid;
		long from = recTo;
		if (recLocal) {
			long at = recAt;
			int seq = recSeq - 1;
			boolean last = !on;
			var raid = recRaid;
			var who = rsn;
			var hash = api.accountHash;
			var owner = recOwner;
			executor.execute(() -> saveLocal(at, seq, last, raid, from + 1, t, who, hash, owner));
		} else if (!keptLive(living(), keptAt, t, !on)) executor.execute(() -> postReplay(tk, from + 1, t, true));
		recTo = t;
		if (!on) recAt = 0;
	}

	/** When a live reply last said keep (the site saves the stream as the recording), or 0. */
	volatile long keptAt;

	/** A chunk the kept stream already covers (fresh keep while live) isn't sent; the end chunk always is. */
	static boolean keptLive(boolean live, long keptAt, long now, boolean end) { return live && !end && keptAt != 0 && now - keptAt < 10_000; }

	boolean recWanted() {
		var m = me;
		boolean site = m != null && (bool(m, "session") || bool(m, "raids") && raidHere() != null);
		if (recAsk != null && m != null && bool(m, "session") == recAsk && site == recAsk) recAsk = null;
		return recAsk != null ? recAsk : site;
	}

	/** Record or Stop pressed: wins over the site's Record session until they agree, and the site is told. */
	void recSet(boolean on) {
		if (localOn()) {
			// On this PC (signed out, or Anvil's recording closed): Stop holds until Start, the site isn't told.
			localStopped = !on;
			clientThread.invoke(() -> {
				rec(on && loggedIn());
				recBox();
			});
			return;
		}
		recAsk = on;
		clientThread.invoke(() -> {
			rec(tapeOn() && loggedIn() && recWanted());
			recBox();
		});
		executor.execute(() -> api.session(on));
	}

	/** Live: every ~1.1 s the new frames go up ("l<start>.<seq>.<end>.<key>"), the whole HUD every 30 s so viewers can join. Never queued. */
	long liveAt, liveTo, liveKey;
	int liveSeq;
	final AtomicInteger liveBusy = new AtomicInteger();
	/** How often a live batch goes: every 2 ticks, or every tick at Low latency (the site's setting, at No delay only). */
	static long liveEvery(boolean low) { return low ? 500 : 1_100; }

	boolean liveLow() { var m = me; return m != null && bool(m, "liveLowLatency"); }

	/** The longest a live batch waits behind busy uploads, carried into the next (the site takes up to 65 s a batch). */
	static final long LIVE_CARRY_MS = 20_000;
	volatile Boolean liveAsk;

	boolean living() { return liveAt != 0; }

	boolean liveWanted() {
		var m = me;
		if (Boolean.FALSE.equals(liveAsk) && recAt == 0) liveAsk = null;
		return liveAsk != null ? liveAsk : recAt != 0 && m != null && bool(m, "liveWithRec");
	}

	void liveSet(boolean on) {
		liveAsk = on;
		clientThread.invoke(() -> {
			// Go live pressed while paused: it already is (the return resumes it). Stop ends it.
			if (!on || liveOut == 0) live(tapeOn() && loggedIn() && liveWanted());
			recBox();
		});
	}

	void live(boolean on) {
		long t = now();
		if (on && liveAt == 0) {
			liveAt = t;
			liveTo = t - 700;
			liveSeq = 0;
			liveKey = 0;
			liveOut = 0;
			// The account the stream is of (its character and hash as the site is told them): another logging in ends it.
			liveAs = api == null ? null : new String[]{api.rsn, api.accountHash};
			// A new stream: its address comes with its first batch.
			liveUrl = null;
		}
		if (liveAt == 0 || on && t - liveTo < (liveOut != 0 ? LIVE_PAUSE_EVERY_MS : liveEvery(liveLow()))) return;
		// Three still going up (a slow link, a big upload ahead of them): this one waits and goes with the next,
		// its ticks kept. Skipping it would leave a hole in the numbers, and viewers stop at a hole until the
		// next whole-HUD batch (up to 30 s). Only past LIVE_CARRY_MS is the stretch let go.
		boolean busy = on && liveBusy.get() >= 3;
		if (busy && t - liveTo < LIVE_CARRY_MS) return;
		boolean key = !busy && t - liveKey >= 30_000;
		if (key) liveKey = t;
		var tk = "l" + liveAt + "." + liveSeq++ + "." + (on ? 0 : 1) + "." + (key ? 1 : 0);
		long from = on ? liveTo + 1 : liveTo - 1_200;
		if (!busy) {
			liveBusy.incrementAndGet();
			boolean k = key;
			executor.execute(() -> {
				try {
					postReplay(tk, from, t, k);
				} finally {
					liveBusy.decrementAndGet();
				}
			});
		}
		liveTo = t;
		if (!on) liveAt = liveOut = 0;
	}

	/** Logged out or hopping: the stream holds this long (viewers see Logged out, back soon), then ends. */
	static final long LIVE_PAUSE_MAX_MS = 10 * 60_000;
	/** While paused, a batch this often (pause ticks only): the site keeps hearing from the stream. */
	static final long LIVE_PAUSE_EVERY_MS = 5_000;
	/** When the pause began (0: not paused) and why (SceneTape.PAUSE_OUT, PAUSE_HOP). */
	long liveOut;
	int liveWhy;
	/** The stream's character and account hash, as at its start (ReelApi rsn, accountHash). */
	volatile String[] liveAs;

	/** Logged out or hopping while live: the stream pauses (a hop then the login screen is logged out). */
	void livePause(int why, long t) {
		if (liveAt == 0) return;
		if (liveOut == 0) liveOut = t;
		liveWhy = why;
		tape.pause(t, why);
	}

	/**
	 * Client thread, every second: while paused, a pause tick and (every LIVE_PAUSE_EVERY_MS) a batch. Ended past
	 * LIVE_PAUSE_MAX_MS, or when live is no longer allowed (signed out, the recording switch, Stop pressed).
	 */
	void liveBeat(long t) {
		if (liveAt == 0 || liveOut == 0) return;
		if (t - liveOut >= LIVE_PAUSE_MAX_MS || !tapeOn() || Boolean.FALSE.equals(liveAsk)) {
			tape.pause(t, liveWhy);
			live(false);
			return;
		}
		tape.pause(t, liveWhy);
		live(true);
	}

	/**
	 * Logged in again while paused: the same account resumes the same stream, its next batch whole so viewers
	 * resync. Another account ends it here, cut now, before that account's first tick, and the tape starts afresh.
	 */
	void liveBack(String accountHash) {
		if (liveAt == 0 || liveOut == 0) return;
		var as = liveAs;
		if (as != null && !empty(as[1]) && !as[1].equals(accountHash)) {
			liveCut(null);
			tape.clear();
			return;
		}
		liveOut = 0;
		liveKey = 0;
	}

	/** The stream ends now (another account, the plugin stopping, the client closing): its last batch cut here and sent as the stream's account on OkHttp's own threads (ours may be stopping). */
	void liveCut(Runnable sent) {
		if (liveAt == 0) {
			if (sent != null) sent.run();
			return;
		}
		long t = now();
		if (liveOut != 0) tape.pause(t, liveWhy);
		var tk = "l" + liveAt + "." + liveSeq++ + ".1.0";
		byte[] gz = null;
		try {
			gz = tape.cut(liveTo - 1_200, t, gson, false, tape.liveKinds);
		} catch (IOException | RuntimeException e) {
		}
		var as = liveAs;
		liveTo = t;
		liveAt = liveOut = 0;
		sendLast(tk, gz, as, sent);
	}

	/** A stream's last batch, sent once without waiting (no retries: the stream ends anyway when the site stops hearing). */
	void sendLast(String token, byte[] gz, String[] as, Runnable sent) {
		if (gz == null || api == null || !signedIn()) {
			if (sent != null) sent.run();
			return;
		}
		try {
			var b = (as == null ? api.req("/api/plugin/replay") : api.reqAs("/api/plugin/replay", as[0], as[1])).header("X-Replay-Token", token);
			api.send(b.post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/gzip"), gz)).build()).enqueue(new okhttp3.Callback() {
				@Override public void onFailure(okhttp3.Call c, IOException e) { if (sent != null) sent.run(); }
				@Override public void onResponse(okhttp3.Call c, okhttp3.Response r) { r.close(); if (sent != null) sent.run(); }
			});
		} catch (IOException | RuntimeException e) {
			if (sent != null) sent.run();
		}
	}

	/** Executor: a chunk of a session kept on this PC; a failed write (a full disk) stops recording here. */
	void saveLocal(long at, int seq, boolean last, String raid, long from, long to, String who, String hash, String owner) {
		var p = pending;
		if (p == null) return;
		try {
			var gz = tape.cut(from, to, gson, true);
			if (gz == null) return;
			var a = tape.assets();
			if (!p.write(at, seq, last, raid, from, to, who, hash, gz, a.get(0), a.get(1), now(), owner)) {
				localOk = false;
				warn("Couldn't save the recording on this PC (is the disk full?), so recording here stopped.");
			}
			localChanged(p);
		} catch (IOException | RuntimeException e) {
		}
	}

	/** Executor: what's on this PC changed; the status line's size and the panel's Saved on this PC list follow. */
	void localChanged(LocalTapes p) {
		localBytes = p.bytes();
		var f = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm");
		var rows = new ArrayList<Object[]>();
		for (var r : p.recordings()) {
			var name = p.who(r[0])[0];
			var at = java.time.Instant.ofEpochMilli(r[0]).atZone(java.time.ZoneId.systemDefault());
			rows.add(new Object[]{r[0], (name.isEmpty() ? "Recording" : name) + ", " + f.format(at) + ", " + Math.max(1, r[1] / 60_000) + " min", name});
		}
		var pn = panel;
		if (pn != null) pn.saved(rows);
	}

	/** Export pressed (Swing thread): where to save it, then the file written off the client and Swing threads. */
	void exportRecording(long at, String name) {
		var p = pending;
		if (p == null) return;
		var chosen = new Filepath.Chooser().setIsSave().setAcceptsFiles().setDialogTitle("Export recording")
			.addExtensionFilter("Anvil Reel recording", "anvilreel").setDefaultExtension("anvilreel")
			.setFileName(LocalTapes.fileName(name, at, java.time.ZoneId.systemDefault())).showDialog((java.awt.Component) panel);
		if (chosen == null || chosen.isEmpty()) return;
		var f = chosen.get(0);
		browseExec.execute(() -> {
			String say;
			try {
				int n;
				try (var out = f.openOutputStream()) {
					n = p.export(at, out);
				}
				if (n > 0) say = "Saved as " + f.getFileName() + ". Upload it on Anvil's Replays page (anvilosrs.com/replays).";
				else {
					f.deleteIfExists();
					say = "Nothing of that recording is left on this PC.";
				}
			} catch (IOException | RuntimeException e) {
				say = "Couldn't export the recording there.";
			}
			var msg = say;
			SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(panel, msg, "Anvil Reel", JOptionPane.INFORMATION_MESSAGE));
		});
	}

	/**
	 * Signed in: what this PC kept signed out (recordings, moments, OBS clips) is asked about in the Me tab, once a
	 * sign-in and again when more appear, and goes up only after Upload. What was recorded signed in goes up by itself.
	 */
	void offerPending() {
		var p = pending;
		var k = kept;
		if (p == null || !signedIn() || me == null || closed()) return;
		int n = 0;
		long ms = 0;
		for (var r : p.recordings()) {
			var h = p.who(r[0])[1];
			if (here(h) && !mine(p.owner(r[0]), h)) {
				n++;
				ms += r[1];
			}
		}
		int clips = k == null ? 0 : (int) k.waiting().stream().filter(c -> here(c.hash) && !mine(c.owner, c.hash) && !clipsNotOurs.contains(c)).count();
		var pn = panel;
		if (n + clips == 0 || consent) {
			asking = false;
			if (pn != null) pn.ask(null);
		} else if (!offered || n + clips > askedN || asking && n + clips != askedN) {
			offered = asking = true;
			askedN = n + clips;
			if (pn != null) pn.ask(askLine(n, ms, clips));
		}
		if (!uploading && !full && (nextChunk(p, p.chunks()) != null || k != null && nextClip(k) != null)) startUpload();
	}

	static String askLine(int n, long ms, int clips) {
		var recs = n == 0 ? "" : n + " recording" + (n == 1 ? "" : "s");
		var obs = clips == 0 ? "" : clips + " OBS clip" + (clips == 1 ? "" : "s");
		return "You have " + recs + (n > 0 && clips > 0 ? " and " : "") + obs + " saved on this PC" + (n > 0 ? " (" + Math.max(1, ms / 60_000) + " min)" : "") + ". Upload " + (n + clips == 1 ? "it" : "them") + " to Anvil?";
	}

	/** Upload pressed (the only way anything kept signed out leaves this PC): for this sign-in. */
	void uploadPending() {
		consent = true;
		var pn = panel;
		if (pn != null) pn.ask(null);
		full = false;
		startUpload();
	}

	/** Delete pressed on the ask (Swing thread): asked, then what it asked about (this account's, kept signed out) is gone from this PC. */
	void deletePending() {
		var p = pending;
		var k = kept;
		if (p == null || JOptionPane.showConfirmDialog(panel, "Delete these recordings and clips from this PC? This can't be undone.", "Anvil Reel", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
		keepPending();
		executor.execute(() -> {
			for (var r : p.recordings()) {
				var h = p.who(r[0])[1];
				if (here(h) && !mine(p.owner(r[0]), h) && !(recLocal && recAt == r[0])) p.delete(r[0]);
			}
			// Clips: only those Reel moved into its own folder are deleted; ones in OBS's folder are only forgotten.
			if (k != null) for (var c : k.waiting()) if (here(c.hash) && !mine(c.owner, c.hash) && !clipsNotOurs.contains(c)) k.forget(c);
			localChanged(p);
			show();
		});
	}

	/** Keep on PC pressed: listed under Saved on this PC to export or delete; asked again next sign-in, or when more appear. */
	void keepPending() {
		asking = false;
		var pn = panel;
		if (pn != null) pn.ask(null);
	}

	/** Delete pressed on a row of Saved on this PC (Swing thread): asked, then gone from this PC. */
	void deleteRecording(long at) {
		var p = pending;
		if (p == null || JOptionPane.showConfirmDialog(panel, "Delete this recording from this PC?", "Anvil Reel", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
		executor.execute(() -> {
			p.delete(at);
			localChanged(p);
			show();
		});
	}

	/**
	 * The oldest chunk this login may send now: of the account logged in, not still recording, and either recorded
	 * signed in by this very Anvil sign-in or let go by Upload.
	 */
	LocalTapes.Chunk nextChunk(LocalTapes p, List<LocalTapes.Chunk> all) {
		for (var x : all) {
			if (notOurs.contains(x.recAt) || recLocal && recAt == x.recAt) continue;
			var h = p.who(x.recAt)[1];
			if (here(h) && (consent || mine(p.owner(x.recAt), h))) return x;
		}
		return null;
	}

	LocalClips.Clip nextClip(LocalClips k) {
		for (var c : k.waiting()) if (!clipsNotOurs.contains(c) && here(c.hash) && (consent || mine(c.owner, c.hash))) return c;
		return null;
	}

	/** Of the game account logged in now (one kept without a hash: the site judges its name). */
	boolean here(String hash) { return empty(hash) || hash.equals(api.accountHash); }

	/**
	 * Goes up without asking: saved signed in by this same person (the site's owner id, or for one saved before the site
	 * sent it, this very sign-in's token hash), of the game account logged in now. An unknown or missing owner is asked about.
	 */
	boolean mine(String owner, String hash) {
		if (empty(owner) || empty(hash) || !hash.equals(api.accountHash)) return false;
		var o = siteOwner;
		return o != null && owner.equals(o) || owner.equals(idOf(api == null ? null : api.token));
	}

	/**
	 * This person, as kept beside what they saved: the site's owner id (the same for every sign-in of theirs), or a hash
	 * of this sign-in's token while the site hasn't said (the token itself never goes to disk there).
	 */
	String anvilId() {
		var o = siteOwner;
		return o != null ? o : idOf(api == null ? null : api.token);
	}

	/** The config's `owner`, when it is one (hex, as the site makes it): anything else is as if it weren't sent. */
	static String ownerOf(JsonObject config) {
		var o = str(config, "owner");
		return o.matches("[0-9a-f]{16,64}") ? o : null;
	}

	static String idOf(String token) {
		if (empty(token)) return null;
		try {
			var d = java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			var b = new StringBuilder();
			for (int i = 0; i < 12; i++) b.append(String.format("%02x", d[i]));
			return b.toString();
		} catch (java.security.NoSuchAlgorithmException e) {
			return null;
		}
	}

	void startUpload() {
		if (uploading) return;
		uploading = true;
		executor.execute(this::uploadNext);
	}

	/** The site's storage is full: uploads stop, everything stays on this PC; said once, tried again in an hour (and on the next start or sign-in). */
	void storageFull() {
		uploading = false;
		if (!full) {
			var p = pending;
			var h = p == null ? 0 : p.hours();
			warn("Your Anvil storage is full. " + String.format("%.1f", h) + " hours are still saved on this PC. Free space or upgrade to upload them.");
		}
		full = true;
		show();
		executor.schedule(this::startUpload, 1, HOURS);
	}

	/**
	 * Executor: the oldest replay chunk on this PC goes up as its session's (the site applies its usual rules
	 * and quotas, and never deletes anything older to fit it), then is deleted once taken; then the clips.
	 * One at a time, slower when the site says so; what is left resumes on the next sign-in or start.
	 */
	void uploadNext() {
		var p = pending;
		if (p == null || !uploading || !signedIn() || closed()) {
			uploading = false;
			return;
		}
		var all = p.chunks();
		var c = nextChunk(p, all);
		long wait = upGap;
		try {
			if (c == null) {
				offLater = false;
				boolean none = uploadClip();
				if (offLater) wait = 3_600_000;
				else if (none) {
					uploading = false;
					localChanged(p);
					if (consent) tell(notOurs.isEmpty() ? "Your recordings from this PC are uploaded." : "Uploaded what this login can: the rest are of characters on another account.");
					show();
					return;
				}
			} else {
				var who = p.who(c.recAt);
				if (empty(who[0])) who[0] = api.rsn;
				var gz = LocalTapes.read(c.file);
				var a = api.call(api.reqAs("/api/plugin/replay", who[0], who[1]).header("X-Replay-Token", c.token(LocalTapes.lastHeld(all, c))).header("X-Replay-Backlog", "1")
					.post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/gzip"), gz)).build());
				int code = (int) a[0];
				var err = a[1] == null ? "" : str((JsonObject) a[1], "error");
				if (code == 401) {
					uploading = false;
					return;
				}
				if (code == 507) {
					storageFull();
					return;
				}
				if (code == 200) {
					full = false;
					for (var kind : new String[]{"img", "rl"}) for (var h : arr(obj((JsonObject) a[1], "need"), kind)) {
						var b = p.asset(c.recAt, kind, h.getAsString());
						if (b != null) api.call(api.reqAs("/api/plugin/replay/asset?kind=" + kind + "&hash=" + h.getAsString(), who[0], who[1])
							.post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("img".equals(kind) ? "image/png" : "application/json"), b)).build());
					}
					c.file.deleteIfExists();
					upGap = Math.max(15_000, upGap * 9 / 10);
				} else if (code == 409 && err.contains("recording_off")) wait = 3_600_000; // recording closed on Anvil: kept, asked again later
				else if (code == 409 && err.contains("character") || code == 403) notOurs.add(c.recAt);
				else if (code == 400 || code == 409 || code == 410 || code == 413) c.file.deleteIfExists();
				else if (code == 429 && err.contains("today")) wait = 3_600_000;
				else {
					upGap = Math.min(300_000, upGap * 2);
					wait = upGap;
				}
				p.evict(now());
				localChanged(p);
			}
		} catch (IOException | RuntimeException e) {
			upGap = Math.min(300_000, upGap * 2);
			wait = upGap;
		}
		if (!uploading) return;
		show();
		executor.schedule(this::uploadNext, wait, MILLISECONDS);
	}

	/**
	 * One clip kept on this PC: its moment sent again (as backlog: clips only, never the feed) for the site's
	 * clip order, then the file under it. True when none is left. A 507 stops the upload (uploading false).
	 */
	boolean uploadClip() throws IOException {
		var k = kept;
		var c = k == null ? null : nextClip(k);
		if (c == null) return true;
		var e = c.event != null ? c.event.deepCopy() : obj("kind", "clip");
		var key = "b" + c.at;
		e.addProperty("key", key);
		if (!e.has("at")) e.addProperty("at", java.time.Instant.ofEpochMilli(c.at).toString());
		var ev = new JsonArray();
		ev.add(e);
		// As the character it is of: the site refuses (403) one this login doesn't own, and it stays for that login.
		var as = new String[]{empty(c.rsn) ? api.rsn : c.rsn, empty(c.rsn) ? api.accountHash : c.hash};
		var a = api.eventsAs(ev, true, as[0], as[1]);
		if (recordingOff(a)) return false;
		if ((int) a[0] == 403) {
			clipsNotOurs.add(c);
			return false;
		}
		String token = null;
		if ((int) a[0] == 200) for (var el : arr((JsonObject) a[1], "clips")) {
			var o = el.getAsJsonObject();
			if (key.equals(str(o, "key")) && o.has("token") && !o.get("token").isJsonNull()) token = o.get("token").getAsString();
		}
		if ((int) a[0] != 200) throw new IOException("events " + a[0]);
		var f = k.file(c);
		if (f == null) {
			k.forget(c);
			return false;
		}
		var bytes = c.bytes > 30 << 20 ? null : read(f);
		// The site didn't order it (Clips off, or its limits), or it can't be sent: not kept waiting.
		if (token == null || bytes == null) {
			k.uploaded(c);
			return false;
		}
		var sent = api.sendClipAs(f.getFileName(), bytes, token, true, as[0], as[1]);
		if (recordingOff(sent)) return false;
		int code = (int) sent[0];
		if (code == 403) {
			clipsNotOurs.add(c);
			return false;
		}
		if (code == 507) {
			storageFull();
			return false;
		}
		if (code == 401 || code == 503 || code / 100 == 5) throw new IOException("clip " + code);
		full = false;
		k.uploaded(c);
		return false;
	}

	/** A backlog upload refused because Anvil's recording isn't open: kept on this PC, asked again in an hour. */
	volatile boolean offLater;

	boolean recordingOff(Object[] a) {
		var o = a[1] instanceof JsonObject ? (JsonObject) a[1] : null;
		int code = (int) a[0];
		boolean off = o != null && (o.has("recording") && !bool(o, "recording") || (code == 409 || code == 429) && str(o, "error") != null && str(o, "error").contains("recording_off"));
		if (off) offLater = true;
		return off;
	}

	/** Executor: frames from..to as a v2 tape under its token; then what the site asked for (images, settings), once each. */
	void postReplay(String token, long from, long to, boolean full) {
		try {
			// Only the chat kinds the person shows there (their "What chat shows on stream" switches on the site).
			var gz = tape.cut(from, to, gson, full, token.startsWith("l") ? tape.liveKinds : tape.recKinds);
			if (gz == null) return;
			var body = gz;
			// A live batch says where the player is (the Live tab's "doing what", shown only as of the delay); never while hidden.
			int where = token.startsWith("l") && !tape.brb && liveOut == 0 ? region : -1;
			var req = (java.util.function.Supplier<okhttp3.Request>) () -> {
				var b = api.req("/api/plugin/replay").header("X-Replay-Token", token);
				if (where >= 0) b.header("X-Reel-Region", Integer.toString(where));
				return b.post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/gzip"), body)).build();
			};
			// A live batch lost to a blip (a 502 while the site swaps containers, a dropped connection) is sent again
			// after a short pause: viewers stop at a missing batch until the next whole-HUD one. The site files batches by
			// number, so one that lands after the batch behind it still plays in order.
			java.util.function.Consumer<Object[]> after = a -> {
				if (a != null) try { answered(token, a); } catch (IOException | RuntimeException e) { }
			};
			if (token.startsWith("l")) retried(() -> api.call(req.get()), LIVE_TRIES, 400, (r, ms) -> executor.schedule(r, ms, MILLISECONDS), after);
			else after.accept(api.call(req.get()));
		} catch (IOException | RuntimeException e) {
		}
	}

	/** Executor: the site's answer to a posted replay: the live address, then the images and settings it asked for. */
	void answered(String token, Object[] a) throws IOException {
		boolean ok = (int) a[0] == 200;
		// The stream's own address, for Open my live and Copy link.
		if (token.startsWith("l")) keptAt = ok && bool((JsonObject) a[1], "keep") ? now() : 0;
		if (ok && token.startsWith("l") && a[1] != null) {
			// The site's own link (a public stream at the streamer's name), else the stream's key.
			var path = str((JsonObject) a[1], "path");
			if (path != null && path.matches("/live/[A-Za-z0-9_-]{1,64}")) liveUrl = ReelApi.site + path;
			else if (ReelApi.sitePath("/live/" + str((JsonObject) a[1], "live")) != null && str((JsonObject) a[1], "live").matches("[A-Za-z0-9_-]{1,64}")) liveUrl = ReelApi.site + "/live/" + str((JsonObject) a[1], "live");
		}
		if (ok && token.indexOf('.') < 0) tell("Replay saved.");
		var need = ok && a[1] != null ? obj((JsonObject) a[1], "need") : null;
		for (var kind : new String[]{"img", "rl"}) for (var h : arr(need, kind)) {
			var b = tape.asset(kind, h.getAsString());
			if (b != null) api.call(api.req("/api/plugin/replay/asset?kind=" + kind + "&hash=" + h.getAsString())
				.post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("img".equals(kind) ? "image/png" : "application/json"), b)).build());
		}
	}

	/** Tries a live batch gets. */
	static final int LIVE_TRIES = 3;

	interface Post { Object[] call() throws IOException; }

	/** Runs a step after a pause (the plugin's executor; tests run it at once). */
	interface Later { void after(Runnable r, long ms); }

	/**
	 * A POST tried again while it gets no answer or a gateway error (502, 503, 504), `tries` times in all, each try
	 * scheduled after a growing pause (never a sleeping thread). `then` gets the last answer, or null for none.
	 */
	static void retried(Post p, int tries, long pauseMs, Later later, java.util.function.Consumer<Object[]> then) { retried(p, 1, tries, pauseMs, later, then); }

	static void retried(Post p, int i, int tries, long pauseMs, Later later, java.util.function.Consumer<Object[]> then) {
		Object[] a = null;
		try {
			a = p.call();
			int code = (int) a[0];
			if (code < 502 || code > 504) {
				then.accept(a);
				return;
			}
		} catch (IOException e) {
		}
		if (i >= tries) then.accept(a);
		else later.after(() -> retried(p, i + 1, tries, pauseMs, later, then), pauseMs * i);
	}

	// ---- Hide screen, the REC and LIVE boxes ----

	void brb() {
		boolean b = !tape.brb;
		tape.brb(b);
		tell(b ? "Stream hidden: viewers see Be right back." : "Stream shown again.");
		show();
	}

	final HotkeyListener brbKey = new HotkeyListener(() -> config.brbKey()) {
		@Override
		public void hotkeyPressed() { brb(); }
	};

	InfoBox recBox, liveBox;

	void recBox() {
		recBox = box(recBox, recAt != 0, Color.RED, () -> {
			long s = (now() - recAt) / 1000;
			return s < 3600 ? s / 60 + ":" + String.format("%02d", s % 60) : s / 3600 + "h" + String.format("%02d", s / 60 % 60);
		}, msg("recTip"), "Stop", "Recording");
		liveBox = box(liveBox, liveAt != 0, ReelPanel.RED, () -> tape.brb ? "BRB" : "LIVE", msg("liveTip"), "End", "Stream");
		if (liveBox != null && liveBox.getMenuEntries().size() < 2) liveBox.getMenuEntries().add(new OverlayMenuEntry(MenuAction.RUNELITE_INFOBOX, "Hide", "Stream"));
	}

	InfoBox box(InfoBox b, boolean on, Color c, Supplier<String> text, String tip, String op, String target) {
		if (on == (b != null)) return b;
		if (b != null) infoBoxes.removeInfoBox(b);
		else {
			var img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
			var g = img.createGraphics();
			g.setColor(c);
			g.fillOval(3, 3, 10, 10);
			g.dispose();
			b = new InfoBox(img, this) {
				@Override
				public String getText() { return text.get(); }

				@Override
				public Color getTextColor() { return c; }
			};
			b.setTooltip(tip);
			b.getMenuEntries().add(new OverlayMenuEntry(MenuAction.RUNELITE_INFOBOX, op, target));
			infoBoxes.addInfoBox(b);
		}
		show();
		return on ? b : null;
	}

	@Subscribe
	void onInfoBoxMenuClicked(InfoBoxMenuClicked e) {
		if (e.getInfoBox() == recBox) recSet(false);
		if (e.getInfoBox() == liveBox) {
			if ("Hide".equals(e.getEntry().getOption())) brb();
			else liveSet(false);
		}
	}

	// ---- Saying things ----

	void show() {
		var p = panel;
		if (p == null) return;
		var in = signedIn();
		var m = me;
		// Above the OBS card: only what the card doesn't say (the steps say the rest).
		var obsLine = in ? m != null && bool(m, "obs") ? "" : "OBS video is off in your Anvil settings."
			: ReelApi.webhookOk(config.webhook()) ? "Clips go to your Discord webhook." : "Signed out, clips need a Discord webhook in Reel's settings.";
		var mb = String.format("%.0f MB", localBytes / 1048576.0);
		// The status card: a dot and a headline (red while recording or live, orange recording on this PC, green signed in), and a quieter line.
		boolean r = recAt != 0, l = liveAt != 0;
		boolean shut = closed(), here = r && recLocal;
		var head = !in ? (localOn() && r ? "Recording on this PC (" + mb + ")" : "Not signed in") : here ? "Recording on this PC (" + mb + ")" : r && l ? "Recording and live" : l ? (liveOut != 0 ? "Live, paused while logged out" : "Live") : r ? "Recording" : "Signed in";
		var dot = here ? ReelPanel.GOLD : r || l ? ReelPanel.RED : !in ? (localOn() && r ? ReelPanel.GOLD : ReelPanel.FAINT) : ReelPanel.GREEN;
		var more = !in ? (localOn() && r ? "Sign in to upload and watch them." : localOn() && localStopped ? "Recording on this PC is stopped." : empty(status) || "Signed out.".equals(status) ? "The moments you clip are saved on this PC." : status) : status.replaceFirst("^Signed in\\.\\s*", "");
		if (in && full) more = String.format("Anvil storage is full: %.1f h waiting on this PC.", pending == null ? 0 : pending.hours());
		else if (in && uploading) more = "Uploading from this PC (" + mb + " left).";
		if (in && shut) obsLine = "";
		p.closed(shut);
		p.show(head, dot, more, in, tapeOn() || localOn(), tapeOn(), r, l, tape.brb, obsLine);
		p.me(rsn, l ? liveAt : 0);
	}

	void tell(String s) { say(s, false); }

	void warn(String s) { say(s, true); }

	/** The site's chat look (config `look`, the one Anvil's lines follow); null: Anvil's defaults. */
	volatile JsonObject look;

	void say(String s, boolean warn) {
		clientThread.invokeLater(() -> {
			if (loggedIn()) client.addChatMessage(ChatMessageType.CONSOLE, "", chatLine(look, s, warn, opaque()), null);
		});
	}

	/** Opaque chatbox: fixed mode, or resizable with transparency off (Anvil's opaqueBox). */
	boolean opaque() { return !client.isResized() || client.getVarbitValue(VarbitID.CHATBOX_TRANSPARENCY) == 0; }

	void safely(Runnable r) {
		try {
			r.run();
		} catch (RuntimeException e) {
			log.debug("Anvil Reel", e);
		}
	}
}
