package com.anvilreel;

import static org.junit.Assert.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.Test;

/** A clip's poster: the game view less the chat box, private messages painted over, small. */
public class PosterShotTest {
	@Test public void theChatBoxIsCutOffTheBottom() {
		var r = PosterShot.area(new Rectangle(0, 0, 1000, 700), new Rectangle(0, 535, 519, 165), new ArrayList<>());
		assertEquals(new Rectangle(0, 0, 1000, 535), r);
	}

	@Test public void fixedModeKeepsTheWholeViewOutsideTheChatBox() {
		// Fixed: the game view is 512 x 334 at (4, 4); the chat box sits below it.
		assertEquals(new Rectangle(4, 4, 512, 334), PosterShot.area(new Rectangle(4, 4, 512, 334), new Rectangle(0, 338, 519, 165), new ArrayList<>()));
	}

	@Test public void noPosterWhenTooLittleIsLeft() {
		assertNull(PosterShot.area(new Rectangle(0, 0, 1000, 700), new Rectangle(0, 200, 519, 500), new ArrayList<>()));
		assertNull(PosterShot.area(new Rectangle(0, 0, 1000, 700), new Rectangle(0, 0, 1000, 700), new ArrayList<>()));
	}

	@Test public void onlyWhatIsInTheViewIsPaintedOver() {
		var blank = new ArrayList<>(List.of(new Rectangle(10, 400, 300, 80), new Rectangle(0, 600, 100, 50)));
		PosterShot.area(new Rectangle(0, 0, 1000, 700), new Rectangle(0, 535, 519, 165), blank);
		assertEquals(List.of(new Rectangle(10, 400, 300, 80)), blank);
	}

	@Test public void privateLinesArePaintedOverAndTheJpegIsSmall() throws Exception {
		var img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
		var g = img.createGraphics();
		g.setColor(Color.WHITE);
		g.fillRect(0, 0, 1280, 720);
		g.dispose();
		// Stretched: the frame is twice the client's own size.
		var p = new PosterShot.Plan(new Rectangle(0, 0, 640, 300), List.of(new Rectangle(100, 100, 50, 20)), 640, 360);
		var j = PosterShot.jpeg(img, p);
		assertNotNull(j);
		assertTrue(j.length <= PosterShot.MAX_BYTES);
		var out = ImageIO.read(new ByteArrayInputStream(j));
		assertEquals(PosterShot.WIDTH, out.getWidth());
		assertEquals(300, out.getHeight());
		assertTrue("painted over", (out.getRGB(125, 110) & 0xff) < 30);
		assertTrue("the rest kept", (out.getRGB(400, 200) & 0xff) > 220);
	}

	@Test public void aFrameScaledDifferentlyEachWayIsRefused() throws Exception {
		var img = new BufferedImage(1280, 600, BufferedImage.TYPE_INT_RGB);
		assertNull(PosterShot.jpeg(img, new PosterShot.Plan(new Rectangle(0, 0, 640, 300), List.of(), 640, 360)));
	}

	/** A Client answering only what the plan reads: logged in, a 1000 x 700 view, widgets as given. */
	static net.runelite.api.Client client(Map<Integer, Rectangle> widgets) {
		return (net.runelite.api.Client) java.lang.reflect.Proxy.newProxyInstance(PosterShotTest.class.getClassLoader(), new Class<?>[]{net.runelite.api.Client.class}, (o, m, a) -> {
			switch (m.getName()) {
				case "getGameState": return net.runelite.api.GameState.LOGGED_IN;
				case "getViewportWidth": return 1000;
				case "getViewportHeight": return 700;
				case "getViewportXOffset": case "getViewportYOffset": return 0;
				case "getRealDimensions": return new Dimension(1000, 700);
				case "getWidget": {
					var b = a.length == 1 ? widgets.get((Integer) a[0]) : null;
					return b == null ? null : java.lang.reflect.Proxy.newProxyInstance(PosterShotTest.class.getClassLoader(), new Class<?>[]{net.runelite.api.widgets.Widget.class}, (wo, wm, wa) ->
						"getBounds".equals(wm.getName()) ? new Rectangle(b) : "isHidden".equals(wm.getName()) ? false : null);
				}
				default: return null;
			}
		});
	}

	@Test public void anEmptySplitChatAndTheWorldSwitcherAreAlwaysPaintedOverWithAMargin() {
		var p = PosterShot.plan(client(Map.of(net.runelite.api.gameval.InterfaceID.PmChat.CONTAINER, new Rectangle(10, 300, 300, 100), net.runelite.api.gameval.InterfaceID.Worldswitcher.UNIVERSE, new Rectangle(700, 100, 200, 300), net.runelite.api.gameval.InterfaceID.Chatbox.UNIVERSE, new Rectangle(0, 535, 519, 165))), false);
		assertNotNull(p);
		assertEquals(List.of(new Rectangle(4, 294, 312, 112), new Rectangle(694, 94, 212, 312)), p.blank);
		assertEquals("cut a margin above the chat box", new Rectangle(0, 0, 1000, 529), p.r);
	}

	@Test public void hiddenOrWorldHiderMeansNoPlanAndNoSend() {
		var c = client(Map.of());
		assertNotNull(PosterShot.plan(c, false));
		assertNull("hidden when the frame came", PosterShot.plan(c, true));
		assertTrue(PosterShot.stillOk(false));
		assertFalse("hidden by the time it was encoded", PosterShot.stillOk(true));
		var was = SceneTape.hw;
		try {
			SceneTape.hw = true;
			assertNull(PosterShot.plan(c, false));
			assertFalse("World Hider turned on before sending", PosterShot.stillOk(false));
		} finally {
			SceneTape.hw = was;
		}
	}
}
