package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import javax.swing.*;
import net.runelite.client.util.Filepath;
import okhttp3.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** Anvil's recording switch off (`recording: false`): Reel records nothing for the site, offers and uploads nothing, keeps every file, and backs off quietly. */
public class RecordingClosedTest {
	@Rule public TemporaryFolder tmp = new TemporaryFolder();
	final List<Request> sent = new ArrayList<>();
	int code = 200;
	String body = "{}";
	final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
		var r = chain.request();
		sent.add(r);
		return new Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x").body(ResponseBody.create(MediaType.parse("application/json"), body)).build();
	}).build();
	final ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1);

	@After public void done() { exec.shutdownNow(); }

	static JsonObject cfg(String s) { return new JsonParser().parse(s).getAsJsonObject(); }

	ReelPlugin plugin(boolean open) {
		var p = new ReelPlugin();
		p.api = new ReelApi(http, new Gson());
		p.api.token = "tok";
		p.api.accountHash = "123";
		p.executor = exec;
		p.me = cfg("{\"mine\":true,\"replays\":" + open + ",\"recording\":" + open + "}");
		p.pending = new LocalTapes(Filepath.Unchecked.getRooted(tmp.getRoot().toPath()).join("pending"), 1 << 30);
		long at = System.currentTimeMillis() - 100_000;
		assertTrue(p.pending.write(at, 0, true, "", at, at + 45_000, "Zezima", "123", new byte[]{1, 2, 3}, Map.of(), Map.of(), System.currentTimeMillis(), ReelPlugin.idOf("tok")));
		return p;
	}

	@Test public void theFlag() {
		assertTrue(ReelPlugin.shut(cfg("{\"recording\":false}")));
		assertFalse(ReelPlugin.shut(cfg("{\"recording\":true}")));
		assertFalse("a site from before the switch is open", ReelPlugin.shut(cfg("{\"mine\":true}")));
		assertFalse(ReelPlugin.shut(null));
	}

	@Test public void closedNothingIsRecordedForTheSiteOfferedOrUploaded() {
		var p = plugin(false);
		assertTrue(p.closed());
		assertFalse("no tape for the site", p.tapeOn());
		p.offerPending();
		assertFalse("no upload prompt", p.offered);
		p.uploading = true;
		p.uploadNext();
		assertFalse(p.uploading);
		assertTrue("nothing sent", sent.isEmpty());
		assertEquals("the recording stays on this PC", 1, p.pending.chunks().size());
	}

	@Test public void aBacklogChunkRefusedForTodayIsKeptAndAskedAgainInAnHour() {
		var p = plugin(true);
		assertFalse(p.closed());
		code = 429;
		body = "{\"error\":\"recording_off: recording isn't open on Anvil today\",\"recording\":false}";
		p.uploading = true;
		p.uploadNext();
		assertEquals(1, sent.size());
		assertEquals("1", sent.get(0).header("X-Replay-Backlog"));
		assertEquals("kept", 1, p.pending.chunks().size());
		var next = (ScheduledFuture<?>) exec.getQueue().peek();
		assertNotNull("asked again", next);
		assertTrue(next.getDelay(TimeUnit.MINUTES) >= 59);
	}

	@Test public void aBacklogChunkRefused409RecordingOffIsNeverDeleted() {
		var p = plugin(true);
		code = 409;
		body = "{\"error\":\"recording_off\",\"recording\":false}";
		p.uploading = true;
		p.uploadNext();
		assertEquals(1, sent.size());
		assertEquals("kept on disk", 1, p.pending.chunks().size());
		var next = (ScheduledFuture<?>) exec.getQueue().peek();
		assertNotNull(next);
		assertTrue(next.getDelay(TimeUnit.MINUTES) >= 59);
	}

	@Test public void aBacklogClipRefusedRecordingOffStaysWaiting() throws Exception {
		var p = plugin(true);
		p.pending.deleteAll();
		var obs = tmp.newFolder("Videos").toPath();
		java.nio.file.Files.write(obs.resolve("clip.mp4"), new byte[]{1, 2});
		p.kept = new LocalClips(Filepath.Unchecked.getRooted(tmp.getRoot().toPath().resolve("clips")), new Gson(), 1L << 40, 100);
		p.kept.obs = Filepath.Unchecked.getRooted(obs);
		var c = p.kept.add(Filepath.Unchecked.getRooted(obs).join("clip.mp4"), false, cfg("{\"kind\":\"pet\"}"), "Pet", false, System.currentTimeMillis());
		assertNotNull(c);
		c.owner = ReelPlugin.idOf("tok");
		c.hash = "123";
		// The moment is answered with recording off: kept, nothing marked uploaded.
		code = 409;
		body = "{\"error\":\"recording_off\",\"recording\":false}";
		p.uploading = true;
		p.uploadNext();
		assertEquals(1, p.kept.waiting().size());
		assertTrue(java.nio.file.Files.exists(obs.resolve("clip.mp4")));
		var next = (ScheduledFuture<?>) exec.getQueue().peek();
		assertNotNull(next);
		assertTrue(next.getDelay(TimeUnit.MINUTES) >= 59);
	}

	@Test public void closedTheTabsSayItAndAskNothing() throws Exception {
		var site = new ReelBrowseTest.Site();
		var b = ReelBrowseTest.tab(site, true);
		b.closed = () -> true;
		SwingUtilities.invokeAndWait(b::reload);
		ReelBrowseTest.flush();
		assertTrue(ReelBrowseTest.text(b.rows).contains("Recording isn't open yet"));
		assertTrue(site.asked.isEmpty());
		b.closed = () -> false;
		SwingUtilities.invokeAndWait(b::reload);
		ReelBrowseTest.flush();
		assertEquals("open again: it loads", 1, site.asked.size());
	}
}
