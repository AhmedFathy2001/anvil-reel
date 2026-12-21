package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import net.runelite.client.util.Filepath;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** Reel's OBS clips: moved from OBS's folder (only the one it saved), kept for upload, capped and aged; left in OBS's folder, never deleted. */
public class LocalClipsTest {
	@Rule public TemporaryFolder tmp = new TemporaryFolder();
	static final long DAY = 86_400_000L, NOW = 1_800_000_000_000L;
	Path obsDir, reel;

	@Before public void dirs() throws Exception {
		obsDir = tmp.newFolder("Videos").toPath();
		reel = tmp.getRoot().toPath().resolve("runelite/anvil-reel/clips");
	}

	LocalClips store(long cap, int keep) {
		var s = new LocalClips(Filepath.Unchecked.getRooted(reel), new Gson(), cap, keep);
		s.obs = Filepath.Unchecked.getRooted(obsDir);
		return s;
	}

	String obsFile(String name, int bytes) throws Exception {
		Files.write(obsDir.resolve(name), new byte[bytes]);
		return obsDir.resolve(name).toString();
	}

	LocalClips.Clip add(LocalClips s, String path, boolean take, JsonObject e, String caption, boolean up, long at) { return s.add(Filepath.Unchecked.getRooted(obsDir).join(Paths.get(path).getFileName().toString()), take, e, caption, up, at); }

	static JsonObject pet() { return new JsonParser().parse("{\"kind\":\"pet\",\"itemName\":\"Pet snakeling\"}").getAsJsonObject(); }

	@Test public void theSavedClipMovesIntoReelsFolderAndNothingElseInObsFolderIsTouched() throws Exception {
		Files.write(obsDir.resolve("my own recording.mkv"), new byte[]{9});
		var s = store(1L << 40, 100);
		var c = add(s, obsFile("Replay 1.mp4", 100), true, pet(), "Bob got a pet", false, NOW);
		assertTrue(c.moved);
		assertFalse(Files.exists(obsDir.resolve("Replay 1.mp4")));
		assertTrue(Files.exists(obsDir.resolve("my own recording.mkv")));
		assertTrue(s.file(c).isFile());
		assertTrue(Files.exists(reel.resolve(c.name)));
		assertEquals(100, c.bytes);
		// A new start reads the list back: still waiting, with its moment.
		var again = store(1L << 40, 100);
		assertEquals(1, again.waiting().size());
		assertEquals("pet", again.waiting().get(0).event.get("kind").getAsString());
	}

	@Test public void leftInObsFolderReelNeverDeletesItAndForgetsItOnceUploaded() throws Exception {
		var s = store(1L << 40, 100);
		var c = add(s, obsFile("Replay 2.mp4", 10), false, null, null, false, NOW);
		assertFalse(c.moved);
		assertTrue(Files.exists(obsDir.resolve("Replay 2.mp4")));
		s.uploaded(c);
		assertTrue(s.waiting().isEmpty());
		assertTrue(s.clips.isEmpty());
		// Aged out, or deleted from the list: the file stays.
		var d = add(s, obsFile("Replay 3.mp4", 10), false, null, null, false, NOW - 20 * DAY);
		s.evict(NOW, null);
		assertTrue(Files.exists(obsDir.resolve("Replay 3.mp4")));
		assertFalse(s.clips.contains(d));
	}

	@Test public void overTheSizeCapUploadedClipsGoOldestFirstAndAWaitingOneStays() throws Exception {
		var s = store(1L << 40, 100);
		var waiting = add(s, obsFile("w.mp4", 400), true, null, null, false, NOW - 3 * DAY);
		var old = add(s, obsFile("old.mp4", 400), true, null, null, true, NOW - 2 * DAY);
		var newer = add(s, obsFile("new.mp4", 400), true, null, null, true, NOW - DAY);
		s.capBytes = 900;
		s.evict(NOW, null);
		assertTrue("waiting: only the age takes it", s.file(waiting).isFile());
		assertFalse("the oldest uploaded went", s.file(old).isFile());
		assertTrue(s.file(newer).isFile());
		assertEquals(800, s.bytes());
	}

	@Test public void at14DaysAWaitingClipGoesWithANote() throws Exception {
		var s = store(1L << 40, 100);
		var c = add(s, obsFile("a.mp4", 10), true, null, null, false, NOW - 15 * DAY);
		List<LocalClips.Clip> noted = new ArrayList<>();
		s.evict(NOW, noted::add);
		assertEquals(List.of(c), noted);
		assertFalse(s.file(c).isFile());
		assertTrue(s.waiting().isEmpty());
	}

	@Test public void clipsLeftInObsFolderAreRememberedUpToTheCountOldestForgottenFirst() throws Exception {
		var s = store(1L << 40, 2);
		for (int i = 0; i < 4; i++) add(s, obsFile("r" + i + ".mp4", 10), false, null, null, false, NOW - (10 - i) * 60_000);
		var w = s.waiting();
		assertEquals(2, w.size());
		assertTrue(w.get(0).name.endsWith("r2.mp4"));
		for (int i = 0; i < 4; i++) assertTrue("files untouched", Files.exists(obsDir.resolve("r" + i + ".mp4")));
	}

	@Test public void aFileThePlayerMovedOrDeletedIsDroppedQuietly() throws Exception {
		var s = store(1L << 40, 100);
		add(s, obsFile("gone.mp4", 10), false, null, null, false, NOW);
		var kept = add(s, obsFile("here.mp4", 10), false, null, null, false, NOW);
		Files.delete(obsDir.resolve("gone.mp4"));
		assertEquals(List.of(kept), s.waiting());
	}

	@Test public void aMoveAcrossDrivesIsACopyCheckedWholeThenTheOriginalDeleted() throws Exception {
		obsFile("x.mp4", 1234);
		var src = Filepath.Unchecked.getRooted(obsDir).join("x.mp4");
		Files.createDirectories(reel);
		var to = Filepath.Unchecked.getRooted(reel).join("x.mp4");
		LocalClips.move(src, to);
		assertFalse(src.exists());
		assertEquals(1234, to.size());
	}

	@Test public void anythingElseInReelsClipsFolderGoesAt14Days() throws Exception {
		Files.createDirectories(reel.resolve("obs"));
		var old = reel.resolve("obs/old recording.mkv");
		var fresh = reel.resolve("obs/new recording.mkv");
		Files.write(old, new byte[]{1});
		Files.write(fresh, new byte[]{1});
		old.toFile().setLastModified(System.currentTimeMillis() - 20 * DAY);
		store(1L << 40, 100).evict(System.currentTimeMillis(), null);
		assertFalse(Files.exists(old));
		assertTrue(Files.exists(fresh));
	}
}
