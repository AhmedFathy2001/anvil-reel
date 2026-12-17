package com.anvilreel;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

/** OBS setup's steps: what each state ticks, says and reports to the site. */
public class ObsSetupTest {
	@Test public void eachStateTicksTheStepsBeforeItAndSaysWhatToFix() {
		assertArrayEquals(new ObsSetup.Mark[]{ObsSetup.Mark.DONE, ObsSetup.Mark.NOW, ObsSetup.Mark.TODO, ObsSetup.Mark.TODO}, ObsSetup.marks(ObsSetup.State.BAD_PASSWORD));
		assertTrue(Arrays.stream(ObsSetup.marks(ObsSetup.State.READY)).allMatch(m -> m == ObsSetup.Mark.DONE));
		assertEquals(ObsSetup.Mark.NOW, ObsSetup.marks(ObsSetup.State.UNREACHABLE)[0]);
		assertEquals("Open OBS, then let Reel talk to it: in OBS click Tools, WebSocket Server Settings, and tick Enable WebSocket server.", ObsSetup.line(ObsSetup.State.UNREACHABLE, 0));
		assertTrue(ObsSetup.line(ObsSetup.State.BAD_PASSWORD, 0).startsWith("Paste OBS's password"));
		assertTrue(ObsSetup.line(ObsSetup.State.NO_BUFFER, 0).startsWith("Press Let Reel set it up"));
		assertTrue(ObsSetup.line(ObsSetup.State.BAD_FOLDER, 0).startsWith("Pick a folder just for clips in OBS"));
		assertEquals("OBS is ready: clips keep the last 30 s", ObsSetup.line(ObsSetup.State.READY, 30));
		assertEquals("OBS is ready", ObsSetup.line(ObsSetup.State.READY, 0));
	}

	@Test public void theSiteGetsItsOwnNamesForEveryState() {
		var wire = new ArrayList<String>();
		for (var s : ObsSetup.State.values()) wire.add(s.wire);
		// lib/reelObs OBS_STATES, in the same order.
		assertEquals(List.of("unreachable", "badPassword", "noBuffer", "badFolder", "ready"), wire);
		assertEquals(ObsSetup.State.values().length - 1, ObsSetup.STEPS.length);
	}

	@Test public void theBufferCoversAClipAndChatHearsOnceWhenItBreaks() {
		assertEquals(30, ObsSetup.bufferFor(10));
		assertEquals(55, ObsSetup.bufferFor(55));
		assertEquals(120, ObsSetup.bufferFor(600));
		assertEquals("OBS clips stopped. Open OBS, then let Reel talk to it: in OBS click Tools, WebSocket Server Settings, and tick Enable WebSocket server.", ObsSetup.broke(ObsSetup.State.READY, ObsSetup.State.UNREACHABLE));
		assertNull("still broken: said already", ObsSetup.broke(ObsSetup.State.UNREACHABLE, ObsSetup.State.BAD_PASSWORD));
		assertNull(ObsSetup.broke(ObsSetup.State.NO_BUFFER, ObsSetup.State.READY));
		assertNull(ObsSetup.broke(ObsSetup.State.READY, ObsSetup.State.READY));
	}
}
