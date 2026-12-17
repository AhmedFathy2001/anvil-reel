package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.io.IOException;
import java.util.*;
import okhttp3.*;
import org.junit.Test;

/** Not signed in, Reel sends nothing to Anvil: every call it has, and only the player's own webhook leaves. */
public class SignedOutTest {
	final List<HttpUrl> sent = new ArrayList<>();
	final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
		var r = chain.request();
		sent.add(r.url());
		return new Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
			.body(ResponseBody.create(MediaType.parse("application/json"), "{\"live\":{},\"items\":[]}")).build();
	}).build();
	final ReelApi api = new ReelApi(http, new Gson());

	interface Io { void run() throws IOException; }

	static void quiet(Io r) {
		try {
			r.run();
		} catch (IOException ignored) {
		}
	}

	@Test public void noSiteRequestWhileSignedOut() {
		api.rsn = "Zezima";
		api.accountHash = "123";
		assertFalse(api.signedIn());
		quiet(() -> api.browse("/api/reel/live?scope=everyone&limit=15"));
		quiet(() -> api.browse("/api/reel/clips?scope=explore&limit=15"));
		quiet(() -> api.image("/api/reel/clips/1/thumb"));
		assertNull(api.myLive());
		assertNull(api.config());
		api.session(true);
		assertFalse(api.liveClanChat());
		api.obsStatus("ready", 30);
		assertNull(api.missedClips(60_000));
		api.signOut();
		quiet(() -> api.events(new JsonArray()));
		quiet(() -> api.events(new JsonArray(), true));
		quiet(() -> api.postClip("a.mp4", new byte[]{1}, "t"));
		quiet(() -> api.postReplay(new byte[]{1}, "t"));
		assertNull(api.openPush(new WebSocketListener() {}));
		for (var u : sent) assertFalse("reached Anvil signed out: " + u, ReelApi.toSite(u));
		assertTrue(sent.isEmpty());

		// The player's own webhook is the one thing that may go out.
		quiet(() -> api.postWebhook("https://discord.com/api/webhooks/1/x", "hi", "a.mp4", new byte[]{1}, null));
		assertEquals(1, sent.size());
		assertFalse(ReelApi.toSite(sent.get(0)));
	}

	@Test public void signInItselfIsTheOneSiteCallAllowed() {
		api.authStart();
		assertEquals(1, sent.size());
		assertEquals("/api/plugin/auth/start", sent.get(0).encodedPath());
	}

	@Test public void signedInCallsGoThrough() throws IOException {
		api.token = "tok";
		api.browse("/api/reel/live?scope=everyone&limit=15");
		assertEquals(1, sent.size());
		assertTrue(ReelApi.toSite(sent.get(0)));
	}
}
