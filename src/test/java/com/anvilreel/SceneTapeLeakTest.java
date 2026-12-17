package com.anvilreel;

import static org.junit.Assert.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import net.runelite.api.TileItem;
import net.runelite.api.coords.WorldPoint;
import org.junit.Assume;
import org.junit.Test;

/**
 * Hours of play through the recorder: a 99-player raid whose members keep leaving and joining (new indexes, new gear),
 * NPCs coming and going, objects and ground items spawning and despawning, map loads, interfaces opened and closed,
 * logouts. What the tape keeps must stay flat. A short run in every test run; 100,000 ticks (16.7 hours) with ANVIL_BENCH=1.
 */
public class SceneTapeLeakTest {
	@Test public void aShortRunKeepsItsCollectionsBounded() throws Exception { run(3_000, false); }

	@Test public void aLongRunKeepsTheHeapFlat() throws Exception {
		Assume.assumeTrue(System.getenv("ANVIL_BENCH") != null);
		run(100_000, true);
	}

	static long heap() {
		for (int i = 0; i < 3; i++) System.gc();
		return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
	}

	static void run(int ticks, boolean heap) throws Exception {
		var rig = new TapeRig(99, 25, 40, 20, 3000);
		var t = new SceneTape();
		t.live = true;
		for (var o : rig.locs) t.loc(o, 10);
		var r = new Random(3);
		var items = new ArrayList<TileItem>();
		long now = 1_000_000, h0 = 0, hMax = 0;
		int group = 1000;
		var me = (net.runelite.api.Player) rig.me.proxy;
		System.out.println("tick   | heap MB | frames looks refs last base locs items anims seenAt ims | tape KB");
		for (int i = 1; i <= ticks; i++) {
			rig.churn(3, 1);
			rig.now = now;
			rig.events(t, 25, 25);
			// Objects: two come, two go; every 400 ticks the map loads again with a fresh set.
			for (int k = 0; k < 2; k++) rig.spawnLoc(t, k == 0 && r.nextInt(10) == 0);
			for (int k = 0; k < 2 && rig.locs.size() > 0; k++) t.loc(rig.locs.remove(r.nextInt(rig.locs.size())), -1);
			for (int k = 0; k < 2; k++) {
				int id = r.nextInt(30000), q = 1 + r.nextInt(1000);
				var it = TapeRig.fake(TileItem.class, Map.of("getId", id, "getQuantity", q));
				items.add(it);
				t.item(it, new WorldPoint(rig.me.x, rig.me.y, 0), true);
			}
			while (items.size() > 40) t.item(items.remove(0), null, false);
			if (i % 400 == 0) {
				t.loaded();
				rig.locs.clear();
				for (int k = 0; k < 200; k++) rig.spawnLoc(t, k < 6);
			}
			// An interface opens in place of another every 50 ticks (a bank, a shop, a dialogue: a new group each time).
			if (i % 50 == 0) rig.roots[r.nextInt(rig.roots.length)] = TapeRig.group(group++ % 900 + 1000, 20);
			// A logout every 7,000 ticks: what the plugin does at the login screen.
			if (i % 7_000 == 0) { t.clear(); t.live = false; t.loaded(); t.live = true; }
			for (int f = 0; f < 2; f++) {
				rig.frameState(true);
				now += 300;
				for (var p : rig.shots) t.shot(p, me);
				t.frame(rig.client, now);
			}
			t.tick(rig.client, rig.cm, rig.ib, now);
			if (i % (ticks / 10) == 0) {
				long hb = heap ? heap() : 0;
				if (i == ticks / 5) h0 = hb;
				if (i > ticks / 5) hMax = Math.max(hMax, hb);
				System.out.printf("%6d | %7.1f | %6d %5d %4d %4d %4d %4d %5d %5d %6d %3d | %7d%n", i, hb / 1048576.0, t.frames.size(), t.looks.size(), t.refs.size(), t.last.size(), t.base.size(),
					t.locs.size(), t.items.size(), t.anims.size(), t.seenAt.size(), t.ims.size(), Sizes.of(t) / 1024);
				assertTrue("frames " + t.frames.size(), t.frames.size() <= 202);
				assertTrue("looks " + t.looks.size(), t.looks.size() <= 3001);
				// Every player the tape shows has its look (a cut never goes without one).
				for (var f : t.frames) for (var a : (List<Object[]>) f[2]) if (!((String) a[0]).startsWith("n")) assertTrue("no look for " + SceneTape.ref(a), t.looks.containsKey(SceneTape.ref(a)));
				assertTrue("refs " + t.refs.size(), t.refs.size() <= 3001);
				assertTrue("locs " + t.locs.size(), t.locs.size() <= 500);
				assertTrue("items " + t.items.size(), t.items.size() <= 500);
				assertTrue("anims " + t.anims.size(), t.anims.size() <= t.locs.size());
				assertTrue("seenAt " + t.seenAt.size(), t.seenAt.size() <= SceneTape.MAX_ACTORS);
				// The interface state: every group ever opened stays a key (an empty list), bounded by the game's group ids.
				assertTrue("last " + t.last.size(), t.last.size() < 1_000);
			}
		}
		if (heap) assertTrue("heap grew " + (hMax - h0) / 1048576 + " MB after warm-up", hMax - h0 < 24L << 20);
	}

	/** Rough retained bytes of what the tape holds (its own data; the client's objects it points at count as a reference each). */
	static final class Sizes {
		static long of(Object t) throws ReflectiveOperationException {
			var s = new IdentityHashMap<Object, Boolean>();
			long b = 0;
			for (var f : "frames looks refs last base locs items anims ims seenAt fl".split(" ")) { var x = t.getClass().getDeclaredField(f); x.setAccessible(true); b += size(x.get(t), s); }
			return b;
		}

		static long size(Object o, IdentityHashMap<Object, Boolean> seen) {
			if (o == null || seen.put(o, true) != null) return 0;
			if (o instanceof int[]) return 16 + 4L * ((int[]) o).length;
			if (o instanceof String) return 40 + ((String) o).length();
			if (o instanceof Number || o instanceof Boolean) return 16;
			if (o instanceof Object[]) { long b = 16 + 4L * ((Object[]) o).length; for (var e : (Object[]) o) b += size(e, seen); return b; }
			if (o instanceof Collection) { long b = 24 + 8L * ((Collection<?>) o).size(); for (var e : (Collection<?>) o) b += size(e, seen); return b; }
			if (o instanceof Map) { long b = 48 + 32L * ((Map<?, ?>) o).size(); for (var e : ((Map<?, ?>) o).entrySet()) b += size(e.getKey(), seen) + size(e.getValue(), seen); return b; }
			if (o instanceof int[][]) { long b = 16; for (var e : (int[][]) o) b += size(e, seen); return b; }
			return 0;
		}
	}
}
