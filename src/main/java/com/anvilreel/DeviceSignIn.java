package com.anvilreel;

import static com.anvilreel.Util.*;
import com.google.gson.JsonObject;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.util.LinkBrowser;

/**
 * "Sign in with Discord": the site's device-code flow (/api/plugin/auth/*), asking for a Reel token.
 * Start, open the site's /link-device page, poll until approved, hand the token over. Every step runs on
 * the executor (approval polls are rescheduled, never a sleeping thread); both callbacks arrive there.
 * The browser only ever opens the site's own /link-device page.
 */
@Slf4j
class DeviceSignIn {
	final Supplier<JsonObject> start;
	final Function<String, JsonObject> poll;
	final Consumer<String> browser;
	final BiConsumer<Runnable, Long> scheduler;
	volatile boolean cancelled;
	Consumer<String> status;
	Consumer<String> done;

	DeviceSignIn(Supplier<JsonObject> start, Function<String, JsonObject> poll, Consumer<String> browser, BiConsumer<Runnable, Long> scheduler) {
		this.start = start;
		this.poll = poll;
		this.browser = browser;
		this.scheduler = scheduler;
	}

	DeviceSignIn(ReelApi api, ScheduledExecutorService exec) {
		this(api::authStart, api::authPoll, LinkBrowser::browse, (s, ms) -> exec.schedule(s, ms, TimeUnit.MILLISECONDS));
	}

	/** {@code status}: progress lines for the panel; {@code done}: the token, or null on any failure. Called once. */
	void run(Consumer<String> status, Consumer<String> done) {
		this.status = status;
		var fired = new AtomicBoolean();
		this.done = t -> { if (fired.compareAndSet(false, true)) done.accept(t); };
		schedule(this::begin, 0);
	}

	void begin() {
		var s = start.get();
		var code = str(s, "device_code");
		if (empty(code)) {
			fail(msg("signInUnreachable", URI.create(ReelApi.site).getHost()));
			return;
		}
		var url = !empty(str(s, "verification_url_complete")) ? str(s, "verification_url_complete") : str(s, "verification_url");
		if (!isSiteUrl(ReelApi.site, url)) {
			log.warn("Off-site sign-in URL: {}", url);
			fail(msg("signInBlocked"));
			return;
		}
		browser.accept(url);
		status.accept(msg("signInApprove", str(s, "user_code"), url));
		int every = s.has("interval") ? Math.max(1, s.get("interval").getAsInt()) : 5;
		int expires = s.has("expires_in") ? s.get("expires_in").getAsInt() : 600;
		next(code, every * 1000L, now() + expires * 1000L);
	}

	void next(String code, long everyMs, long deadline) {
		if (now() >= deadline) {
			fail(msg("signInExpired"));
			return;
		}
		schedule(() -> {
			var p = poll.apply(code);
			var st = str(p, "status");
			long every = everyMs;
			switch (st) {
				case "complete":
					if (empty(str(p, "token"))) fail(msg("signInFailed"));
					else {
						status.accept("Signed in.");
						done.accept(str(p, "token"));
					}
					return;
				case "denied":
					fail(msg("signInDenied"));
					return;
				case "expired":
					fail(msg("signInExpired"));
					return;
				case "slow_down":
					every = Math.max(everyMs, (p.has("interval") ? p.get("interval").getAsInt() : 5) * 1000L);
					break;
				default:
			}
			next(code, every, deadline);
		}, everyMs);
	}

	void fail(String m) {
		status.accept(m);
		done.accept(null);
	}

	void cancel() { cancelled = true; }

	void schedule(Runnable step, long ms) {
		scheduler.accept(() -> {
			if (cancelled) return;
			try {
				step.run();
			} catch (RuntimeException e) {
				fail(msg("signInFailed"));
			}
		}, ms);
	}

	/** Only the site's own origin (scheme, host, port) and its /link-device page, with no user info. */
	static boolean isSiteUrl(String site, String url) {
		if (empty(site) || empty(url)) return false;
		try {
			var home = new URI(site);
			var t = new URI(url);
			return t.getScheme() != null && t.getHost() != null && t.getUserInfo() == null && t.getScheme().equalsIgnoreCase(home.getScheme())
				&& t.getHost().equalsIgnoreCase(home.getHost()) && t.getPort() == home.getPort() && t.getPath() != null && t.getPath().startsWith("/link-device");
		} catch (URISyntaxException e) {
			return false;
		}
	}
}
