package com.anvilreel;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.widgets.Widget;
import net.runelite.api.gameval.InterfaceID;

/**
 * A clip's poster: one frame of the game view at its moment, for its Discord post when no OBS clip comes.
 * The chat box is cut off the bottom, split private messages and the world switcher painted over. None at all
 * while the screen is hidden (Be right back) or World Hider is on: another plugin's overlay may show the world.
 * Fail closed: the plan is made for the frame captured (in its listener), checked again before sending, and a
 * frame whose scale isn't the same both ways is not used.
 */
final class PosterShot {
	static final int WIDTH = 640, MAX_BYTES = 120_000;
	/** Painted (and cut) this far past each private area, in the client's own pixels. */
	static final int MARGIN = 6;

	/** The part of the frame kept (r) and what is painted over in it, in the client's own size (w by h). */
	static final class Plan {
		final Rectangle r;
		final List<Rectangle> blank;
		final int w, h;

		Plan(Rectangle r, List<Rectangle> blank, int w, int h) { this.r = r; this.blank = blank; this.w = w; this.h = h; }
	}

	/** Client thread: what a poster may show now, or null when none may be taken. */
	static Plan plan(Client c, boolean hidden) {
		if (hidden || SceneTape.hw || c.getGameState() != GameState.LOGGED_IN) return null;
		// A bank PIN keypad on screen: no poster at all.
		if (shown(c.getWidget(InterfaceID.BankpinKeypad.UNIVERSE))) return null;
		var view = new Rectangle(c.getViewportXOffset(), c.getViewportYOffset(), c.getViewportWidth(), c.getViewportHeight());
		var blank = new ArrayList<Rectangle>();
		// Split private messages and the world switcher: painted over whenever shown, empty or not.
		for (int id : new int[]{InterfaceID.PmChat.CONTAINER, InterfaceID.Worldswitcher.UNIVERSE}) {
			var w = c.getWidget(id);
			if (shown(w)) blank.add(grow(w.getBounds()));
		}
		var chat = c.getWidget(InterfaceID.Chatbox.UNIVERSE);
		var r = area(view, shown(chat) ? grow(chat.getBounds()) : null, blank);
		var d = c.getRealDimensions();
		return r == null || d == null ? null : new Plan(r, blank, d.width, d.height);
	}

	static boolean shown(Widget w) { return w != null && !w.isHidden(); }

	static Rectangle grow(Rectangle b) { return new Rectangle(b.x - MARGIN, b.y - MARGIN, b.width + 2 * MARGIN, b.height + 2 * MARGIN); }

	/** Executor, just before sending: still not hidden and World Hider still off (else the poster goes). */
	static boolean stillOk(boolean hidden) { return !hidden && !SceneTape.hw; }

	/**
	 * The game view less the chat box: cut off at the chat box's top, so no chat line is ever in it. Null when
	 * too little is left to be a picture of the moment (the chat box covers most of it).
	 */
	static Rectangle area(Rectangle view, Rectangle chat, List<Rectangle> blank) {
		var r = new Rectangle(view);
		if (chat != null && chat.intersects(r)) {
			if (chat.y <= r.y) return null;
			r.height = Math.min(r.height, chat.y - r.y);
		}
		if (r.width < 160 || r.height < view.height * 0.4) return null;
		blank.removeIf(b -> !b.intersects(r));
		return r;
	}

	/** Executor: the frame cut to the plan, painted over, scaled to WIDTH at most, as a JPEG under MAX_BYTES (null: it won't fit). */
	static byte[] jpeg(Image img, Plan p) throws IOException {
		int iw = img.getWidth(null), ih = img.getHeight(null);
		if (iw <= 0 || ih <= 0 || p.w <= 0 || p.h <= 0) return null;
		// Stretched mode (or DPI) draws the frame at another size than the client's own the plan is in: the same
		// scale both ways, or no poster (a mask placed by a guessed scale could miss).
		double sx = iw / (double) p.w, sy = ih / (double) p.h;
		if (Math.abs(sx - sy) > 0.01 * Math.max(sx, sy)) return null;
		var r = scale(p.r, sx, sy).intersection(new Rectangle(0, 0, iw, ih));
		if (r.isEmpty()) return null;
		int w = Math.min(WIDTH, r.width), h = Math.max(1, (int) Math.round(r.height * (w / (double) r.width)));
		var out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		var g = out.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(img, 0, 0, w, h, r.x, r.y, r.x + r.width, r.y + r.height, null);
		g.setColor(Color.BLACK);
		double k = w / (double) r.width;
		// A pixel's margin round each, so scaling never lets an edge of one through.
		for (var b : p.blank) {
			var q = scale(b, sx, sy);
			g.fillRect((int) Math.floor((q.x - r.x) * k) - 2, (int) Math.floor((q.y - r.y) * k) - 2, (int) Math.ceil(q.width * k) + 4, (int) Math.ceil(q.height * k) + 4);
		}
		g.dispose();
		for (float q : new float[]{0.8f, 0.65f, 0.5f}) {
			var b = encode(out, q);
			if (b.length <= MAX_BYTES) return b;
		}
		return null;
	}

	static Rectangle scale(Rectangle r, double sx, double sy) {
		int x = (int) Math.floor(r.x * sx), y = (int) Math.floor(r.y * sy);
		return new Rectangle(x, y, (int) Math.ceil((r.x + r.width) * sx) - x, (int) Math.ceil((r.y + r.height) * sy) - y);
	}

	static byte[] encode(BufferedImage img, float quality) throws IOException {
		var wr = ImageIO.getImageWritersByFormatName("jpg").next();
		var o = new ByteArrayOutputStream();
		try (var ios = new MemoryCacheImageOutputStream(o)) {
			wr.setOutput(ios);
			var prm = wr.getDefaultWriteParam();
			prm.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			prm.setCompressionQuality(quality);
			wr.write(null, new IIOImage(img, null, null), prm);
		} finally {
			wr.dispose();
		}
		return o.toByteArray();
	}
}
