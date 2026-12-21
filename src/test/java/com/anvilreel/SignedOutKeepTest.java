package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.*;
import net.runelite.client.util.Filepath;
import okhttp3.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** Signed out, Reel keeps only clipped moments unless Record replays is on, and nothing kept signed out goes up until Upload is pressed. */
public class SignedOutKeepTest {
	@Rule public TemporaryFolder tmp = new TemporaryFolder();
	final List<Request> sent = new CopyOnWriteArrayList<>();
	final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
		var r = chain.request();
		sent.add(r);
		return new Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("x").body(ResponseBody.create(MediaType.parse("application/json"), "{}")).build();
	}).build();
	final ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1);
	static final long NOW = System.currentTimeMillis();

	@After public void done() { exec.shutdownNow(); }

	ReelPlugin plugin(boolean auto) { return plugin(auto ? ReelPlugin.idOf("tok") : null); }

	ReelPlugin plugin(String owner) {
		var p = new ReelPlugin();
		p.api = new ReelApi(http, new Gson());
		p.api.token = "tok";
		p.api.rsn = "Zezima";
		p.api.accountHash = "123";
		p.executor = exec;
		p.me = new JsonParser().parse("{\"mine\":true,\"replays\":true}").getAsJsonObject();
		p.pending = new LocalTapes(Filepath.Unchecked.getRooted(tmp.getRoot().toPath()).join("pending"), 1 << 30);
		assertTrue(p.pending.write(NOW - 100_000, 0, true, "", NOW - 100_000, NOW - 55_000, "Zezima", "123", new byte[]{1, 2, 3}, Map.of(), Map.of(), NOW, owner));
		return p;
	}

	void settle() throws Exception {
		for (int i = 0; i < 50 && exec.getActiveCount() + exec.getQueue().stream().filter(f -> ((ScheduledFuture<?>) f).getDelay(TimeUnit.SECONDS) < 1).count() > 0; i++) Thread.sleep(20);
		Thread.sleep(50);
	}

	@Test public void recordReplaysIsOffByDefault() throws Exception {
		var c = (ReelConfig) Proxy.newProxyInstance(ReelConfig.class.getClassLoader(), new Class<?>[]{ReelConfig.class},
			(o, m, a) -> java.lang.invoke.MethodHandles.privateLookupIn(ReelConfig.class, java.lang.invoke.MethodHandles.lookup()).unreflectSpecial(m, ReelConfig.class).bindTo(o).invokeWithArguments(a == null ? new Object[0] : a));
		assertFalse(c.localRecord());
	}

	@Test public void aMomentKeepsTheSitesWindowAndCloseOnesShareIt() {
		var w = new LocalTapes.Window();
		long t = 1_000_000;
		w.add(t);
		assertNull("its after hasn't passed", w.due(t + 5_000));
		assertArrayEquals(new long[]{t - 25_000, t + 5_000}, w.due(t + 5_700));
		assertNull(w.due(t + 9_000));
		// Two moments 10 s apart: one window; the next one starts where the last ended.
		w.add(t + 20_000);
		w.add(t + 30_000);
		assertArrayEquals(new long[]{t + 5_001, t + 35_000}, w.due(t + 36_000));
		// Moments that keep coming: saved in parts while the last minute still holds them.
		long u = t + 200_000;
		for (long a = u; a < u + 60_000; a += 4_000) {
			w.add(a);
			var d = w.due(a + 1);
			if (d != null) assertTrue(d[1] - d[0] <= LocalTapes.Window.LONGEST + 1);
		}
		// The chat line is said once a window, with its last part (the window then closed).
		var y = new LocalTapes.Window();
		y.add(t);
		for (long a = t; a <= t + 60_000; a += 4_000) y.add(a);
		assertNotNull(y.due(t + 21_000));
		assertTrue("a first part: not yet", y.to != 0);
		assertNotNull(y.due(Long.MAX_VALUE));
		assertEquals("the last part: said now", 0, y.to);
		// A moment already saved adds nothing.
		var x = new LocalTapes.Window();
		x.add(t);
		x.due(Long.MAX_VALUE);
		x.add(t - 10_000);
		assertNull(x.due(Long.MAX_VALUE));
	}

	@Test public void aMomentSavedOnThisPcIsASignedOutRecording() throws Exception {
		var s = new LocalTapes(Filepath.Unchecked.getRooted(tmp.getRoot().toPath()).join("p2"), 1 << 30);
		assertTrue(s.write(NOW - 30_000, 0, true, "", NOW - 30_000, NOW, "Zezima", "123", new byte[]{1}, Map.of(), Map.of(), NOW, null));
		assertEquals(1, s.recordings().size());
		assertNull("waits for Upload", s.owner(NOW - 30_000));
		s.delete(NOW - 30_000);
		assertTrue(s.recordings().isEmpty());
	}

	@Test public void signedOutRecordingsNeverGoUpWithoutUpload() throws Exception {
		var p = plugin(false);
		p.offerPending();
		settle();
		assertTrue("asked", p.offered);
		assertEquals(1, p.askedN);
		assertFalse(p.uploading);
		p.uploading = true;
		p.uploadNext();
		settle();
		assertTrue("nothing sent before Upload", sent.isEmpty());
		assertEquals(1, p.pending.chunks().size());
		// Asked once: again only when more appear.
		p.offered = true;
		p.offerPending();
		assertEquals(1, p.askedN);

		p.uploadPending();
		settle();
		assertEquals(1, sent.size());
		assertEquals("1", sent.get(0).header("X-Replay-Backlog"));
		assertTrue(p.pending.chunks().isEmpty());
	}

	@Test public void signedOutClipsWaitForUploadToo() throws Exception {
		var p = plugin(false);
		p.pending.deleteAll();
		var obs = tmp.newFolder("Videos").toPath();
		java.nio.file.Files.write(obs.resolve("clip.mp4"), new byte[]{1, 2});
		p.kept = new LocalClips(Filepath.Unchecked.getRooted(tmp.getRoot().toPath().resolve("clips")), new Gson(), 1L << 40, 100);
		p.kept.obs = Filepath.Unchecked.getRooted(obs);
		p.kept.add(Filepath.Unchecked.getRooted(obs).join("clip.mp4"), false, null, "Pet", false, NOW);
		p.offerPending();
		p.uploading = true;
		p.uploadNext();
		settle();
		assertTrue(sent.isEmpty());
		assertEquals(1, p.kept.waiting().size());
	}

	@Test public void theSignedInBacklogStillGoesUpByItself() throws Exception {
		var p = plugin(true);
		p.offerPending();
		settle();
		assertEquals("nothing to ask", 0, p.askedN);
		assertEquals(1, sent.size());
		assertEquals("1", sent.get(0).header("X-Replay-Backlog"));
		assertTrue(p.pending.chunks().isEmpty());
	}

	@Test public void anotherAnvilSignInNeverSendsItByItself() throws Exception {
		var p = plugin(ReelPlugin.idOf("someone else's token"));
		p.offerPending();
		settle();
		assertTrue("nothing sent", sent.isEmpty());
		assertEquals("asked instead", 1, p.askedN);
	}

	static final String OWNER = "0123456789abcdef";

	@Test public void theSitesOwnerIdStillMatchesAfterSigningInAgain() throws Exception {
		var p = plugin(OWNER);
		p.api.token = "a new sign-in";
		p.siteOwner = OWNER;
		p.offerPending();
		settle();
		assertEquals("nothing to ask", 0, p.askedN);
		assertEquals(1, sent.size());
		assertTrue(p.pending.chunks().isEmpty());
	}

	@Test public void anotherPersonsOwnerIdIsAskedAbout() throws Exception {
		var p = plugin("fedcba9876543210");
		p.siteOwner = OWNER;
		p.offerPending();
		settle();
		assertTrue("nothing sent", sent.isEmpty());
		assertEquals("asked instead", 1, p.askedN);
	}

	@Test public void anOwnerIdSavedBeforeTheSiteSaidIsAskedAbout() throws Exception {
		var p = plugin(OWNER);
		p.offerPending();
		settle();
		assertTrue("the site hasn't said who this is: nothing sent", sent.isEmpty());
		assertEquals(1, p.askedN);
	}

	@Test public void anOlderItemsTokenHashStillMatchesThisSignIn() throws Exception {
		var p = plugin(true);
		p.siteOwner = OWNER;
		p.offerPending();
		settle();
		assertEquals(0, p.askedN);
		assertEquals(1, sent.size());
	}

	@Test public void theOwnerKeptIsTheSitesWhenItSaysOne() {
		var p = plugin(false);
		assertEquals("no owner from the site: the token hash", ReelPlugin.idOf("tok"), p.anvilId());
		p.siteOwner = OWNER;
		assertEquals(OWNER, p.anvilId());
		assertFalse("no owner, no match", p.mine(null, "123"));
		assertFalse(p.mine("", "123"));
		assertFalse("another account", p.mine(OWNER, "999"));
		assertTrue(p.mine(OWNER, "123"));
		var c = new JsonParser().parse("{\"owner\":\"" + OWNER + "\"}").getAsJsonObject();
		assertEquals(OWNER, ReelPlugin.ownerOf(c));
		assertNull("not sent", ReelPlugin.ownerOf(new JsonObject()));
		assertNull("not one the site makes", ReelPlugin.ownerOf(new JsonParser().parse("{\"owner\":\"../x\"}").getAsJsonObject()));
	}

	@Test public void anotherGameAccountNeverSendsItAndIsNotEvenListed() throws Exception {
		var p = plugin(true);
		p.api.accountHash = "999";
		p.offerPending();
		settle();
		assertTrue(sent.isEmpty());
		assertEquals("waits for its own account", 0, p.askedN);
		p.uploadPending();
		settle();
		assertTrue("not even after Upload", sent.isEmpty());
		assertEquals(1, p.pending.chunks().size());
	}

	@Test public void aKeptClipGoesUpAsItsOwnCharacterOnlyForItsOwnSignIn() throws Exception {
		var p = plugin(true);
		p.pending.deleteAll();
		var obs = tmp.newFolder("Videos").toPath();
		java.nio.file.Files.write(obs.resolve("clip.mp4"), new byte[]{1, 2});
		p.kept = new LocalClips(Filepath.Unchecked.getRooted(tmp.getRoot().toPath().resolve("clips")), new Gson(), 1L << 40, 100);
		p.kept.obs = Filepath.Unchecked.getRooted(obs);
		var c = p.kept.add(Filepath.Unchecked.getRooted(obs).join("clip.mp4"), false, null, "Pet", false, NOW);
		c.owner = ReelPlugin.idOf("other");
		c.rsn = "Zezima";
		c.hash = "123";
		p.offerPending();
		settle();
		assertTrue("another sign-in's: not by itself", sent.isEmpty());
		c.owner = ReelPlugin.idOf("tok");
		p.uploading = true;
		p.uploadNext();
		assertEquals("this sign-in's, this account: by itself", 1, sent.size());
		assertEquals("Zezima", sent.get(0).header("X-RSN"));
		assertEquals("123", sent.get(0).header("X-Account-Hash"));
	}

	@Test public void theAskSaysHowMuch() {
		assertEquals("You have 2 recordings saved on this PC (3 min). Upload them to Anvil?", ReelPlugin.askLine(2, 180_000, 0));
		assertEquals("You have 1 recording and 1 OBS clip saved on this PC (1 min). Upload them to Anvil?", ReelPlugin.askLine(1, 5_000, 1));
		assertEquals("You have 1 OBS clip saved on this PC. Upload it to Anvil?", ReelPlugin.askLine(0, 0, 1));
	}
}
