package com.anvilreel;

import static org.junit.Assert.*;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import net.runelite.client.util.Filepath;
import okhttp3.WebSocket;
import org.junit.Test;

public class ObsClipsTest
{
	@Test
	public void authMatchesTheObsWebsocketDocsExample()
	{
		assertEquals("1Ct943GAT+6YQUUX47Ia/ncufilbe6+oD6lY+5kaCu4=", ObsClips.auth("supersecretpassword",
			"lM1GncleQOaCu9lT1yeUZhFYnqhsLLP1G5lAGo3ixaI=", "+IxH4CnCiqpX1rM9scsNynZzbOe4KhDeYcTNS3PDaeY="));
	}

	@Test
	public void clipIsOnlyAFreshVideoInsideObsOwnFolderAndNeverALink() throws Exception
	{
		File dir = Files.createTempDirectory("obs").toFile();
		File mp4 = new File(dir, "Replay 2026-11-29.MP4");
		Files.write(mp4.toPath(), new byte[]{1, 2, 3});
		File empty = new File(dir, "Replay empty.mkv");
		empty.createNewFile();
		File txt = new File(dir, "notes.txt");
		Files.write(txt.toPath(), new byte[]{1});
		File outside = Files.createTempFile("elsewhere", ".mp4").toFile();
		Files.write(outside.toPath(), new byte[]{1, 2, 3});
		File link = new File(dir, "Replay link.mp4");
		File named = new File(dir, "holiday.mp4");
		File sr = new File(dir, "2026-12-19 08-47-19.mp4");
		Files.write(sr.toPath(), new byte[]{1, 2, 3});
		Files.write(named.toPath(), new byte[]{1, 2, 3});
		Files.createSymbolicLink(link.toPath(), outside.toPath());

		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		assertNull("Reel's folder not known yet", obs.clip("localhost", mp4.getPath()));
		obs.obsDir = Filepath.Unchecked.getRooted(dir.toPath());
		assertEquals("Replay 2026-11-29.MP4", obs.clip("localhost", mp4.getPath()).getFileName());
		assertNotNull(obs.clip("127.0.0.1", mp4.getPath()));
		assertNotNull(obs.clip("[::1]", mp4.getPath()));
		assertNull(obs.clip("192.168.1.20", mp4.getPath()));
		assertNull(obs.clip("localhost", empty.getPath()));
		assertNull(obs.clip("localhost", txt.getPath()));
		assertNull(obs.clip("localhost", dir.getPath()));
		assertNull(obs.clip("localhost", new File(dir, "gone.mp4").getPath()));
		assertNull("not OBS's folder", obs.clip("localhost", outside.getPath()));
		assertNull("not named as OBS names a replay", obs.clip("localhost", named.getPath()));
		assertNotNull("Source Record's own date-only name", obs.clip("localhost", sr.getPath()));
		assertNotNull("a trailing separator and (on Windows) case don't matter", obs.clip("localhost", dir.getPath() + File.separator + File.separator + sr.getName()));
		assertNull("no way around through ..", obs.clip("localhost", dir.getPath() + File.separator + ".." + File.separator + outside.getName()));
		assertNull("a relative path", obs.clip("localhost", "clips/a.mp4"));
		obs.batchAt = System.currentTimeMillis() + 60_000;
		assertNull("made before we asked for the save", obs.clip("localhost", mp4.getPath()));
		obs.batchAt = 0;
		mp4.setLastModified(System.currentTimeMillis() - 600_000);
		assertNull(obs.clip("localhost", mp4.getPath()));
	}

	/** A peer posing as OBS names a folder: only a file NAME in Reel's own folder is ever read. */
	@Test
	public void aFakeObsCantPointClipsAtAnotherFolder() throws Exception
	{
		File mine = Files.createTempDirectory("reelobs").toFile();
		File other = Files.createTempDirectory("other").toFile();
		File theirs = new File(other, "Replay 2026-12-12.mkv");
		Files.write(theirs.toPath(), new byte[]{1, 2, 3});
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.obsDir = Filepath.Unchecked.getRooted(mine.toPath());
		assertNull("another folder", obs.clip("localhost", theirs.getPath()));
		assertNull("a folder inside it", obs.clip("localhost", mine.getPath() + "/sub/" + theirs.getName()));
		assertNull("through ..", obs.clip("localhost", mine.getPath() + "/../" + other.getName() + "/" + theirs.getName()));
		assertNull("same name, not there", obs.clip("localhost", mine.getPath() + "/" + theirs.getName()));
		assertTrue("nothing read or moved", theirs.isFile());
	}

	@Test
	public void obsReportsItsFoldersAndNothingIsAddedToObsUntilAllowed()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		int[] asked = {0};
		ObsClips obs = new ObsClips(null, (path, token) -> got.add(path));
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.ask = () -> asked[0]++;
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.ws = fake(sent);
		obs.tick(true, true, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, "{\"op\":2,\"d\":{}}");
		assertTrue(sent.stream().anyMatch(m -> m.contains("GetRecordDirectory")));
		obs.onMessage(obs.ws, res("GetRecordDirectory", "d", true, "{\"recordDirectory\":\"" + obs.dirStr().replace("\\", "/") + "/\"}"));
		assertFalse("Reel's folder, whatever the trailing slash", obs.folderBad);
		obs.onMessage(obs.ws, res("GetInputList", "a", true, "{\"inputs\":[{\"inputName\":\"RL\"}]}"));
		obs.onMessage(obs.ws, res("GetInputSettings", "RL", true, "{\"inputSettings\":{\"window\":\"RuneLite - Bob:SunAwtFrame:java.exe\"}}"));
		obs.onMessage(obs.ws, shot("vRL", true));
		assertEquals(1, asked[0]);
		assertTrue("the main buffer meanwhile", obs.noSR);
		assertFalse(sent.stream().anyMatch(m -> m.contains("CreateSourceFilter") || m.contains("CreateScene") || m.contains("CreateInput")));
		obs.close();
	}

	@Test
	public void savesDueTogetherShareOneFile()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		WebSocket ws = (WebSocket) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
		ObsClips obs = new ObsClips(null, (path, token) -> got.add(path + "|" + token));
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.ws = ws;
		obs.save("a");
		obs.save(null);
		assertEquals(1, sent.size());
		assertTrue(sent.get(0).contains("SaveReplayBuffer"));
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/c/r.mp4\"}}}");
		assertEquals(List.of("/c/r.mp4|a", "/c/r.mp4|null"), got);
		// A late one in the window gets the same file; a second broadcast is not ours.
		obs.save("b");
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/c/x.mp4\"}}}");
		assertEquals(List.of("/c/r.mp4|a", "/c/r.mp4|null", "/c/r.mp4|b"), got);
		assertEquals(1, sent.size());

		obs.onMessage(ws, "{\"op\":7,\"d\":{\"requestType\":\"GetReplayBufferStatus\",\"requestId\":\"a\",\"responseData\":{\"outputActive\":false}}}");
		assertEquals("Anvil clips: turn on OBS's instant replay (Reel's side panel can do it for you)", ObsClips.warn);
		assertFalse("not started before the player lets Reel set OBS up", sent.stream().anyMatch(m -> m.contains("StartReplayBuffer")));
		obs.mayAdd = true;
		obs.onMessage(ws, "{\"op\":7,\"d\":{\"requestType\":\"GetReplayBufferStatus\",\"requestId\":\"a\",\"responseData\":{\"outputActive\":false}}}");
		assertTrue("then started on connect", sent.get(sent.size() - 1).contains("StartReplayBuffer"));
		int n = sent.size();
		obs.onMessage(ws, "{\"op\":7,\"d\":{\"requestType\":\"StartReplayBuffer\",\"requestStatus\":{\"result\":false,\"code\":604}}}");
		assertEquals("Anvil clips: turn on OBS's instant replay (in OBS: Settings, Output, Replay Buffer)", ObsClips.warn);
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":false}}}");
		assertEquals("a stop the player made is not undone", n, sent.size());
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":true}}}");
		assertNull(ObsClips.warn);
		obs.close();
	}

	static String ev(String type, String data)
	{
		return "{\"op\":5,\"d\":{\"eventType\":\"" + type + "\",\"eventData\":" + data + "}}";
	}

	/** The setup steps follow what OBS says; nothing in OBS changes, and its buffer isn't started, until the player says yes. */
	@Test
	public void setupStepsFollowObsAndNothingChangesWithoutTheYes()
	{
		List<String> sent = new ArrayList<>();
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.ws = fake(sent);
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, "{\"op\":2,\"d\":{}}");
		obs.onMessage(obs.ws, res("GetProfileParameter", "m", true, "{\"parameterValue\":\"Simple\"}"));
		obs.onMessage(obs.ws, res("GetProfileParameter", "t", true, "{\"parameterValue\":\"20\"}"));
		assertEquals(20, obs.bufferSec);
		obs.onMessage(obs.ws, res("GetReplayBufferStatus", "a", true, "{\"outputActive\":false}"));
		assertEquals(ObsSetup.State.NO_BUFFER, obs.state);
		assertFalse("not started without the yes", sent.stream().anyMatch(m -> m.contains("StartReplayBuffer") || m.contains("SetProfileParameter")));

		// The yes: buffer on in the output settings, 30 s (longer than its 20), started; no scene touched off Windows or with a capture.
		obs.src = "RL";
		obs.mayAdd = true;
		assertTrue(obs.setUp(30));
		obs.onMessage(obs.ws, res("GetProfileParameter", "M", true, "{\"parameterValue\":\"Simple\"}"));
		assertTrue(sent.stream().anyMatch(m -> m.contains("SetProfileParameter") && m.contains("\"SimpleOutput\"") && m.contains("\"RecRB\"") && m.contains("\"true\"")));
		assertTrue(sent.stream().anyMatch(m -> m.contains("RecRBTime") && m.contains("\"30\"")));
		assertTrue(sent.stream().anyMatch(m -> m.contains("StartReplayBuffer")));
		assertFalse(sent.stream().anyMatch(m -> m.contains("CreateScene") || m.contains("SetCurrentProgramScene") || m.contains("RemoveScene")));
		obs.onMessage(obs.ws, ev("ReplayBufferStateChanged", "{\"outputActive\":true,\"outputState\":\"OBS_WEBSOCKET_OUTPUT_STARTED\"}"));
		assertEquals(ObsSetup.State.READY, obs.state);
		assertEquals("OBS is ready: clips keep the last 30 s", ObsSetup.line(obs.state, obs.bufferSec));

		// A running buffer that's too short: stopped, then started again to take the new length.
		sent.clear();
		obs.bufferSec = 10;
		obs.setUp(30);
		obs.onMessage(obs.ws, res("GetProfileParameter", "M", true, "{\"parameterValue\":\"Advanced\"}"));
		assertTrue(sent.stream().anyMatch(m -> m.contains("\"AdvOut\"") && m.contains("RecRBTime")));
		assertTrue(sent.stream().anyMatch(m -> m.contains("StopReplayBuffer")));
		obs.onMessage(obs.ws, ev("ReplayBufferStateChanged", "{\"outputActive\":false,\"outputState\":\"OBS_WEBSOCKET_OUTPUT_STOPPED\"}"));
		assertTrue(sent.get(sent.size() - 1).contains("StartReplayBuffer"));

		// Not Reel's folder: the last step, whatever the buffer says; the player is asked once, and yes moves OBS's recording folder.
		int[] asks = {0};
		obs.askMove = () -> asks[0]++;
		obs.noSR = true;
		obs.onMessage(obs.ws, ev("ReplayBufferStateChanged", "{\"outputActive\":true}"));
		obs.onMessage(obs.ws, res("GetRecordDirectory", "d", true, "{\"recordDirectory\":\"/somewhere/else\"}"));
		assertEquals(ObsSetup.State.BAD_FOLDER, obs.state);
		assertEquals(1, asks[0]);
		obs.move = 1;
		obs.moveTried = false;
		sent.clear();
		obs.onMessage(obs.ws, res("GetRecordDirectory", "d", true, "{\"recordDirectory\":\"/somewhere/else\"}"));
		assertTrue(sent.stream().anyMatch(m -> m.contains("SetRecordDirectory") && m.contains("recordDirectory")));
		obs.close();
	}

	@Test
	public void aWrongOrMissingPasswordIsThePasswordStep()
	{
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.ws = fake(new ArrayList<>());
		obs.onClosing(obs.ws, 4009, "Authentication failed");
		assertEquals(ObsSetup.State.BAD_PASSWORD, obs.state);
		obs.ws = fake(new ArrayList<>());
		obs.pw = "";
		obs.onMessage(obs.ws, "{\"op\":0,\"d\":{\"authentication\":{\"salt\":\"s\",\"challenge\":\"c\"}}}");
		assertEquals(ObsSetup.State.BAD_PASSWORD, obs.state);
	}

	@Test
	public void theTestClipIsSavedUnderItsOwnToken()
	{
		List<String> sent = new ArrayList<>(), tokens = new ArrayList<>();
		ObsClips obs = new ObsClips(null, (p, t) -> tokens.add(t));
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		assertFalse("not connected", obs.test());
		obs.ws = fake(sent);
		obs.up = true;
		assertTrue(obs.test());
		assertTrue(sent.get(0).contains("SaveReplayBuffer"));
		obs.onMessage(obs.ws, ev("ReplayBufferSaved", "{\"savedReplayPath\":\"/videos/Replay 1.mkv\"}"));
		assertEquals(List.of("?test"), tokens);
	}

	static WebSocket fake(List<String> sent)
	{
		return (WebSocket) Proxy.newProxyInstance(ObsClipsTest.class.getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
	}

	static String res(String type, String id, boolean ok, String data)
	{
		return "{\"op\":7,\"d\":{\"requestType\":\"" + type + "\",\"requestId\":\"" + id + "\",\"requestStatus\":{\"result\":" + ok + ",\"code\":" + (ok ? 100 : 605) + "},\"responseData\":" + data + "}}";
	}

	@Test
	public void mainBufferSaysOnceWhenOurClientIsNotInTheLiveScene()
	{
		List<String> sent = new ArrayList<>(), said = new ArrayList<>();
		ObsClips obs = identified(sent, new ArrayList<>(), false);
		obs.say = said::add;
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceActive") && sent.get(sent.size() - 1).contains("\"requestId\":\"w\""));
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":false}"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"CurrentProgramSceneChanged\",\"eventData\":{}}}");
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":false}"));
		assertEquals("said once, not on every look", 1, said.size());
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":true}"));
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":false}"));
		assertEquals("and again after it was shown", 2, said.size());
		int n = sent.size();
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"SceneItemEnableStateChanged\",\"eventData\":{}}}");
		assertTrue("hiding or showing a source looks again", sent.size() == n + 1 && sent.get(n).contains("GetSourceActive"));
		assertNull("a look never saves", obs.batch);
		obs.close();
	}

	static ObsClips identified(List<String> sent, List<String> got, boolean perWin)
	{
		ObsClips obs = new ObsClips(null, (path, token) -> got.add(path + "|" + token));
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.mayAdd = true;
		obs.ws = fake(sent);
		obs.tick(true, perWin, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, "{\"op\":2,\"d\":{}}");
		assertTrue(sent.get(0).contains("GetInputList"));
		obs.onMessage(obs.ws, res("GetInputList", "a", true, "{\"inputs\":[{\"inputName\":\"Game\"},{\"inputName\":\"RL\"},{\"inputName\":\"Mic\"}]}"));
		assertTrue(sent.get(3).contains("\"requestType\":\"GetInputSettings\"") && sent.get(3).contains("\"inputName\":\"Game\""));
		obs.onMessage(obs.ws, res("GetInputSettings", "Game", true, "{\"inputSettings\":{\"window\":\"RuneLite - Bob2:SunAwtFrame:java.exe\"}}"));
		obs.onMessage(obs.ws, res("GetInputSettings", "Mic", true, "{\"inputSettings\":{\"device_id\":\"default\"}}"));
		assertNull(obs.src);
		obs.onMessage(obs.ws, res("GetInputSettings", "RL", true, "{\"inputSettings\":{\"capture_window\":\"123\\r\\nRuneLite - Bob\\r\\nRuneLite\"}}"));
		assertNull("not until its picture is checked", obs.src);
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceScreenshot") && sent.get(sent.size() - 1).contains("\"requestId\":\"vRL\""));
		obs.onMessage(obs.ws, shot("vRL", true));
		assertEquals("RL", obs.src);
		return obs;
	}

	/** OBS's own settings are never changed without the yes: no recording folder set, on connect or on a save (Source Record's filter path is Reel's own filter). */
	@Test
	public void obsSettingsAreNeverChanged()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, true);
		obs.save("t");
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"D:/Videos/r.mp4\"}}}");
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.restore();
		for (var m : sent) assertFalse(m, m.contains("SetProfileParameter") || m.contains("GetProfileParameter") || m.contains("SetRecordDirectory"));
		obs.close();
	}

	@Test
	public void perWindowSavesOurSourceRecordBufferAndTakesOnlyOurFile()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, true);
		String f = sent.get(sent.size() - 3);
		assertTrue(sent.get(sent.size() - 2).contains("SetSourceFilterSettings"));
		assertTrue("Source Record saves in Reel's folder", f.contains("\"path\":") && f.contains("reel-obs"));
		String r = sent.get(sent.size() - 1);
		assertTrue(r, r.contains("\"replay_buffer_start\"") && r.contains("\"stop_existing\":true") && r.contains("\"requestId\":\"r\""));
		assertTrue(f, f.contains("CreateSourceFilter") && f.contains("\"sourceName\":\"RL\"") && f.contains("source_record_filter") && f.contains("\"replay_buffer\":true"));
		obs.onMessage(obs.ws, res("CreateSourceFilter", "a", false, "{}").replace("605", "601"));
		assertFalse("already there is fine", obs.noSR);
		obs.save("t");
		obs.onMessage(obs.ws, shot("s", true));
		String v = sent.get(sent.size() - 1);
		assertTrue(v, v.contains("CallVendorRequest") && v.contains("\"vendorName\":\"source-record\"") && v.contains("\"requestType\":\"replay_buffer_save\"") && v.contains("{\"source\":\"RL\",\"filter\":\"Anvil clips\"}"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/main.mp4\"}}}");
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"VendorEvent\",\"eventData\":{\"vendorName\":\"source-record\",\"eventType\":\"replay_buffer_saved\",\"eventData\":{\"path\":\"/other.mp4\",\"filter\":\"Anvil clips\",\"source\":\"Game\"}}}}");
		assertEquals(List.of(), got);
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"VendorEvent\",\"eventData\":{\"vendorName\":\"source-record\",\"eventType\":\"replay_buffer_saved\",\"eventData\":{\"path\":\"/clips/../etc/rl.mp4\",\"filter\":\"Anvil clips\",\"source\":\"RL\"}}}}");
		assertEquals("a path around through ..: not taken", List.of(), got);
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"VendorEvent\",\"eventData\":{\"vendorName\":\"source-record\",\"eventType\":\"replay_buffer_saved\",\"eventData\":{\"path\":\"/clips/Bob/rl.mp4\",\"filter\":\"Anvil clips\",\"source\":\"RL\"}}}}");
		assertEquals(List.of("/clips/Bob/rl.mp4|t"), got);

		// A failed vendor request falls back to the main buffer, checked live first.
		obs.batch = null;
		obs.save("u");
		obs.onMessage(obs.ws, shot("s", true));
		obs.onMessage(obs.ws, res("CallVendorRequest", "a", false, "{}"));
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceActive"));
		obs.close();
	}

	@Test
	public void fallbackSkipsTheSaveWhenOurClientIsNotLive()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, false);
		int n = sent.size();
		obs.save("t");
		obs.onMessage(obs.ws, shot("s", true));
		String q = sent.get(n + 1);
		assertTrue(q, q.contains("GetSourceActive") && q.contains("\"sourceName\":\"RL\""));
		obs.onMessage(obs.ws, res("GetSourceActive", "a", true, "{\"videoActive\":false,\"videoShowing\":true}"));
		assertEquals("nothing saved", n + 2, sent.size());
		assertNull(obs.batch);
		obs.save("u");
		obs.onMessage(obs.ws, shot("s", true));
		obs.onMessage(obs.ws, res("GetSourceActive", "a", true, "{\"videoActive\":true,\"videoShowing\":true}"));
		assertTrue(sent.get(sent.size() - 1).contains("SaveReplayBuffer"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/c/main.mp4\"}}}");
		assertEquals(List.of("/c/main.mp4|u"), got);
		// Another character logs in: find our input again.
		obs.tick(true, false, "Carl", "localhost", 4455, "");
		assertNull(obs.src);
		assertTrue(sent.get(sent.size() - 1).contains("GetInputList"));
		obs.close();
	}

	@Test
	public void noSourceRecordWarnsAndClipsTheMainBuffer()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, true);
		ObsClips.warn = null;
		obs.onMessage(obs.ws, res("CreateSourceFilter", "a", false, "{}").replace("605", "607"));
		assertTrue(obs.noSR);
		assertEquals(ObsClips.SR, ObsClips.warn);
		obs.save("t");
		obs.onMessage(obs.ws, shot("s", true));
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceActive"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":true}}}");
		assertEquals("the buffer turning on keeps it", ObsClips.SR, ObsClips.warn);
		obs.close();
	}

	@Test
	public void turningPerWindowOffClearsTheSourceRecordWarning()
	{
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.nextTry = Long.MAX_VALUE; // no connection attempt
		ObsClips.warn = ObsClips.SR;
		obs.tick(true, true, "Bob", "localhost", 4455, "");
		assertEquals(ObsClips.SR, ObsClips.warn);
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		assertNull(ObsClips.warn);
		obs.close();
	}

	@Test
	public void aMissingHostOrPasswordSaysWhichNotJustUnreachable()
	{
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.tick(true, false, "Bob", " ", 4455, "");
		assertEquals("Anvil clips: check the OBS address in Reel's settings (Advanced)", ObsClips.warn);
		List<String> sent = new ArrayList<>();
		WebSocket ws = (WebSocket) Proxy.newProxyInstance(WebSocket.class.getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
		obs.ws = ws;
		obs.pw = "";
		obs.onMessage(ws, "{\"op\":0,\"d\":{\"rpcVersion\":1,\"authentication\":{\"salt\":\"s\",\"challenge\":\"c\"}}}");
		assertEquals("Anvil clips: paste OBS's password in Reel's side panel", ObsClips.warn);
		assertTrue("no Identify sent", sent.isEmpty());
		assertNull(obs.ws);
		obs.close();
	}

	/** GetSourceScreenshot's answer: a picture, or OBS's 702 for a 0x0 source (a capture of a missing or hidden window). */
	static String shot(String id, boolean ok)
	{
		return ok ? res("GetSourceScreenshot", id, true, "{\"imageData\":\"data:image/png;base64,AA\"}")
			: "{\"op\":7,\"d\":{\"requestType\":\"GetSourceScreenshot\",\"requestId\":\"" + id + "\",\"requestStatus\":{\"result\":false,\"code\":702,\"comment\":\"Failed to render screenshot.\"}}}";
	}

	/** OBS's inputs as recorded on Linux: two xcomposite captures titled "RuneLite - Drenvox" (the launcher client, a dev client) and one of an alt. */
	static ObsClips twoSameTitle(List<String> sent, List<String> said, String us)
	{
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.obsDir = Filepath.Unchecked.getRooted(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).resolve("reel-obs"));
		obs.us = us;
		obs.say = said::add;
		obs.ws = fake(sent);
		obs.tick(true, false, "Drenvox", "localhost", 4455, "");
		obs.onMessage(obs.ws, "{\"op\":2,\"d\":{}}");
		obs.onMessage(obs.ws, res("GetInputList", "a", true, "{\"inputs\":[{\"inputName\":\"Runelite\",\"inputKind\":\"xcomposite_input\"},{\"inputName\":\"Runelite dev 2\",\"inputKind\":\"xcomposite_input\"},{\"inputName\":\"Runelite dev\",\"inputKind\":\"xcomposite_input\"}]}"));
		obs.onMessage(obs.ws, res("GetInputSettings", "Runelite", true, "{\"inputKind\":\"xcomposite_input\",\"inputSettings\":{\"capture_window\":\"92274755\\r\\nRuneLite - Drenvox\\r\\nnet-runelite-client-RuneLite\"}}"));
		obs.onMessage(obs.ws, res("GetInputSettings", "Runelite dev 2", true, "{\"inputKind\":\"xcomposite_input\",\"inputSettings\":{\"capture_window\":\"169869361\\r\\nRuneLite - Drenvox\\r\\ncom-anvilreel-DevClient\"}}"));
		obs.onMessage(obs.ws, res("GetInputSettings", "Runelite dev", true, "{\"inputKind\":\"xcomposite_input\",\"inputSettings\":{\"capture_window\":\"41943173\\r\\nRuneLite - Drenvox mdps\\r\\ncom-anvil-AnvilPluginTest\"}}"));
		assertEquals("only the two titled ours are checked", 2, sent.stream().filter(m -> m.contains("GetSourceScreenshot")).count());
		return obs;
	}

	@Test
	public void twoCapturesWithOurTitlePickOurWindowClassEvenWhenListedSecond()
	{
		List<String> sent = new ArrayList<>(), said = new ArrayList<>();
		ObsClips obs = twoSameTitle(sent, said, "com-anvilreel-DevClient");
		obs.onMessage(obs.ws, shot("vRunelite", true));
		obs.onMessage(obs.ws, shot("vRunelite dev 2", true));
		assertEquals("Runelite dev 2", obs.src);
		assertEquals(List.of(), said);
		// The launcher client picks its own, even when it has no picture: that's said, and nothing is saved from another client.
		sent.clear();
		obs = twoSameTitle(sent, said, "net-runelite-client-RuneLite");
		obs.onMessage(obs.ws, shot("vRunelite", false));
		obs.onMessage(obs.ws, shot("vRunelite dev 2", true));
		assertEquals("Runelite", obs.src);
		assertEquals(1, said.size());
		assertTrue(said.get(0), said.get(0).contains("\"Runelite\" shows nothing"));
	}

	@Test
	public void withoutAClassTheCaptureWithAPictureWinsAndTiesTakeTheFirst()
	{
		List<String> sent = new ArrayList<>(), said = new ArrayList<>();
		ObsClips obs = twoSameTitle(sent, said, null);
		obs.onMessage(obs.ws, shot("vRunelite", false));
		obs.onMessage(obs.ws, shot("vRunelite dev 2", true));
		assertEquals("the dead window loses", "Runelite dev 2", obs.src);
		sent.clear();
		obs = twoSameTitle(sent, said, null);
		obs.onMessage(obs.ws, shot("vRunelite dev 2", true));
		obs.onMessage(obs.ws, shot("vRunelite", true));
		assertEquals("a tie: the first in OBS's list", "Runelite", obs.src);
		assertEquals(List.of(), said);
	}

	@Test
	public void aSourceWithNoPictureIsNeverClippedNorTheMainBufferInstead()
	{
		List<String> sent = new ArrayList<>(), said = new ArrayList<>(), got = new ArrayList<>();
		for (boolean perWin : new boolean[]{false, true})
		{
			sent.clear();
			ObsClips obs = identified(sent, got, perWin);
			obs.say = said::add;
			sent.clear();
			obs.save("t");
			assertTrue(sent.get(0).contains("GetSourceScreenshot") && sent.get(0).contains("\"requestId\":\"s\""));
			obs.onMessage(obs.ws, shot("s", false));
			assertFalse(sent.stream().anyMatch(m -> m.contains("SaveReplayBuffer") || m.contains("replay_buffer_save") || m.contains("GetSourceActive")));
			assertNull(obs.batch);
			assertTrue(said.get(said.size() - 1), said.get(said.size() - 1).startsWith("Clip skipped: OBS's source \"RL\" shows nothing"));
			assertTrue("ours is looked for again", sent.get(sent.size() - 1).contains("GetInputList"));
			obs.close();
		}
		assertEquals(List.of(), got);
	}

	@Test
	public void ourWindowClassComesFromTheMainClass()
	{
		assertEquals("net-runelite-client-RuneLite", ObsClips.cls("net.runelite.client.RuneLite --insecure-write-credentials"));
		assertEquals("com-anvilreel-DevClient", ObsClips.cls("com.anvilreel.DevClient"));
		assertNull(ObsClips.cls("/opt/RuneLite.jar"));
		assertNull(ObsClips.cls(""));
		assertEquals(2, ObsClips.score("1\r\nRuneLite - Bob\r\ncom-x-Y", "com-x-Y"));
		assertEquals(0, ObsClips.score("1\r\nRuneLite - Bob\r\nnet-runelite-client-RuneLite", "com-x-Y"));
		assertEquals("Windows: every Java window is SunAwtFrame", 1, ObsClips.score(null, "com-x-Y"));
	}
}
