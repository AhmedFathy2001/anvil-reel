package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.io.IOException;
import java.util.*;
import okhttp3.*;
import okio.Buffer;
import org.junit.Test;

/** Not signed in: a clip to the player's own Discord webhook (mocked: an interceptor answers, nothing leaves). */
public class WebhookTest {
	final List<Request> sent = new ArrayList<>();
	final List<String> bodies = new ArrayList<>();
	final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
		var r = chain.request();
		sent.add(r);
		var b = new Buffer();
		if (r.body() != null) r.body().writeTo(b);
		bodies.add(b.readUtf8());
		return new Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(ResponseBody.create(MediaType.parse("application/json"), "{}")).build();
	}).build();
	final ReelApi api = new ReelApi(http, new Gson());
	static final String HOOK = "https://discord.com/api/webhooks/123456789/abc-DEF_ghi";

	@Test public void onlyDiscordWebhookAddresses() {
		assertTrue(ReelApi.webhookOk(HOOK));
		assertTrue(ReelApi.webhookOk("https://canary.discord.com/api/webhooks/1/x"));
		assertTrue(ReelApi.webhookOk("https://discordapp.com/api/webhooks/1/x"));
		assertFalse(ReelApi.webhookOk("http://discord.com/api/webhooks/1/x"));
		assertFalse(ReelApi.webhookOk("https://discord.com.evil.com/api/webhooks/1/x"));
		assertFalse(ReelApi.webhookOk("https://evil.com/?https://discord.com/api/webhooks/1/x"));
		assertFalse(ReelApi.webhookOk("https://discord.com/api/webhooks/1/x/../../users/@me"));
		assertFalse(ReelApi.webhookOk(""));
		assertFalse(ReelApi.webhookOk(null));
	}

	@Test public void aClipPostsWithItsVideoAndNoMentions() throws IOException {
		assertEquals(200, api.postWebhook(HOOK, "Bob killed Vorkath (kill 12)", "clip.mp4", new byte[]{1, 2, 3}, "too big"));
		assertEquals(1, sent.size());
		assertEquals(HOOK, sent.get(0).url().toString());
		// Nothing of Anvil's: no token, no character.
		assertNull(sent.get(0).header("Authorization"));
		assertNull(sent.get(0).header("X-RSN"));
		var b = bodies.get(0);
		assertTrue(b.contains("\"content\":\"Bob killed Vorkath (kill 12)\""));
		assertTrue(b.contains("\"allowed_mentions\":{\"parse\":[]}"));
		assertTrue(b.contains("name=\"files[0]\"; filename=\"clip.mp4\""));
		assertFalse(b.contains("too big"));
	}

	@Test public void overDiscordsLimitTheCaptionGoesAloneWithTheNote() throws IOException {
		var big = new byte[(int) ReelApi.WEBHOOK_MAX_BYTES + 1];
		assertEquals(200, api.postWebhook(HOOK, "Bob got a pet", "clip.mp4", big, "lower your OBS bitrate"));
		var b = bodies.get(0);
		assertTrue(b.contains("Bob got a pet\\nlower your OBS bitrate"));
		assertFalse(b.contains("files[0]"));
		// Not read at all (over 10 MB): the same.
		api.postWebhook(HOOK, "Bob got a pet", "clip.mp4", null, "lower your OBS bitrate");
		assertFalse(bodies.get(1).contains("files[0]"));
	}

	@Test public void notAWebhookIsNeverCalled() throws IOException {
		assertEquals(0, api.postWebhook("https://example.com/hook", "x", "clip.mp4", new byte[1], null));
		assertTrue(sent.isEmpty());
	}

	@Test public void signedOutNothingGoesToAnvil() throws IOException {
		assertFalse(api.signedIn());
		assertNull(api.config());
		api.session(true);
		api.signOut();
		assertNull(api.openPush(new WebSocketListener() {}));
		assertTrue(sent.isEmpty());
	}

	@Test public void signInAsksForAReelToken() {
		api.authStart();
		assertEquals(ReelApi.CANONICAL_SITE + "/api/plugin/auth/start", sent.get(0).url().toString());
		assertEquals("{\"client\":\"reel\"}", bodies.get(0));
	}
}
