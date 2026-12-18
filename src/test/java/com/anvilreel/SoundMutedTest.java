package com.anvilreel;

import static org.junit.Assert.*;
import java.util.*;
import net.runelite.api.events.AreaSoundEffectPlayed;
import net.runelite.api.events.SoundEffectPlayed;
import net.runelite.client.eventbus.Subscribe;
import org.junit.Test;

/** A sound a plugin muted (RuneLite's Music mutes) goes marked, so the site can play a replay as the player heard it. */
public class SoundMutedTest {
	@Test public void aMutedSoundCarriesASeventhElementAndAHeardOneStaysSixLong() {
		var t = new SceneTape();
		t.fresh();
		t.snd(2266, 0, -1, -1, 0);
		t.snd(2500, 3, 1000, 2000, 8, true);
		t.snd(2501, 0, 1000, 2000, 8, false);
		assertArrayEquals(new int[]{2266, 0, 0, -1, -1, 0}, t.snd.get(0));
		assertArrayEquals(new int[]{2500, 3, 0, 1000, 2000, 8, 1}, t.snd.get(1));
		assertEquals(6, t.snd.get(2).length);
	}

	@Test public void soundsAreReadAfterTheOtherPluginsHadTheirSay() throws Exception {
		for (var ev : List.of(SoundEffectPlayed.class, AreaSoundEffectPlayed.class)) {
			var m = Arrays.stream(ReelPlugin.class.getDeclaredMethods()).filter(x -> x.getParameterCount() == 1 && x.getParameterTypes()[0] == ev).findFirst().orElseThrow();
			assertTrue(m.getAnnotation(Subscribe.class).priority() < 0);
		}
	}
}
