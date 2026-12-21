package com.anvilreel;

import static com.anvilreel.ReelPanel.*;
import com.google.gson.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.*;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * The Live and Clips tabs: a search box, scope chips, then rows (a still or an accent tile, a title, who and
 * when, a badge). Pages load off the client thread (skeleton rows meanwhile), the search waits for a pause in
 * typing, the next page comes as the list nears its end, and a row opens on Anvil: nothing plays in the
 * client. Swing thread only, apart from the loads.
 */
class ReelBrowse extends JPanel {
	/** Someone live now. */
	static final class Live {
		final String name, activity, url;
		final int viewers;
		final long startedAt;

		Live(String name, String activity, int viewers, long startedAt, String url) {
			this.name = name;
			this.activity = activity;
			this.viewers = viewers;
			this.startedAt = startedAt;
			this.url = url;
		}
	}

	/** A clip: replay (scene) or OBS video. thumb: the site path of its still, or null. */
	static final class Clip {
		final String title, who, url, thumb;
		final long at;
		final int seconds;
		final boolean replay;

		Clip(String title, String who, long at, int seconds, boolean replay, String thumb, String url) {
			this.title = title;
			this.who = who;
			this.at = at;
			this.seconds = seconds;
			this.replay = replay;
			this.thumb = thumb;
			this.url = url;
		}
	}

	/** Where pages come from: the site (ReelApi) in the client, nothing in a test. */
	interface Source {
		Object[] get(String path) throws IOException;

		byte[] image(String path) throws IOException;
	}

	static final int TW = 64, TH = 36, PAGE = 15;
	/** Stills kept in memory, least recently drawn out first. */
	static final int THUMBS = 80;

	final boolean isLive;
	final String path;
	final String[][] scopes;
	final JTextField search;
	final JPanel chips = fit(new GridLayout(1, 0, 4, 0)), rows = column();
	final javax.swing.Timer debounce;
	final Map<String, Image> thumbs = new LinkedHashMap<String, Image>(32, 0.75f, true) {
		protected boolean removeEldestEntry(Map.Entry<String, Image> e) { return size() > THUMBS; }
	};
	final Set<String> fetching = new HashSet<>();
	String scope;
	Source src;
	Executor exec;
	BooleanSupplier signedIn = () -> false, closed = () -> false;
	Runnable signIn = () -> {}, onScope = () -> {};
	Consumer<String> browse = u -> {};
	boolean loaded;
	String next;
	int seq;
	boolean busy;
	JComponent tail;

	/** scopes: {wire name, chip label}. Signed out, nothing is asked: the tab only offers sign-in. */
	ReelBrowse(boolean isLive, String hint, String[][] scopes) {
		super(new BorderLayout());
		setOpaque(false);
		this.isLive = isLive;
		path = isLive ? "/api/reel/live" : "/api/reel/clips";
		this.scopes = scopes;
		scope = scopes[0][0];
		var all = column();
		search = field(hint);
		all.add(search);
		all.add(gap(6));
		all.add(chips);
		all.add(gap(8));
		all.add(rows);
		add(all, BorderLayout.NORTH);
		debounce = new javax.swing.Timer(300, e -> reload());
		debounce.setRepeats(false);
		search.getDocument().addDocumentListener(new DocumentListener() {
			public void insertUpdate(DocumentEvent e) { debounce.restart(); }

			public void removeUpdate(DocumentEvent e) { debounce.restart(); }

			public void changedUpdate(DocumentEvent e) {}
		});
		// Enter: now; Escape: clear; Down: into the list.
		search.addKeyListener(new KeyAdapter() {
			public void keyPressed(KeyEvent e) {
				if (e.getKeyCode() == KeyEvent.VK_ENTER) {
					debounce.stop();
					reload();
				} else if (e.getKeyCode() == KeyEvent.VK_ESCAPE) search.setText("");
				else if (e.getKeyCode() == KeyEvent.VK_DOWN && rows.getComponentCount() > 0 && rows.getComponent(0).isFocusable()) rows.getComponent(0).requestFocusInWindow();
			}
		});
		chips();
	}

	void chips() {
		chips.removeAll();
		for (var s : scopes) chips.add(chip(s[1], s[0].equals(scope), () -> pick(s[0])));
		chips.revalidate();
		chips.repaint();
	}

	void pick(String s) {
		if (s.equals(scope)) return;
		scope = s;
		chips();
		onScope.run();
		reload();
	}

	/** The tab came into view: its first page, once. */
	void shown() { if (!loaded) reload(); }

	/** Signed in or out: what may be asked changed. */
	void reset() {
		loaded = false;
		if (isShowing()) reload();
	}

	String query() { return search.getText().replaceAll("\\s+", " ").trim(); }

	// ---- Loading ----

	void reload() {
		loaded = true;
		int my = ++seq;
		next = null;
		busy = false;
		if (!signedIn.getAsBoolean()) {
			empty("Sign in to watch", isLive ? "Sign in to Anvil to see who's live: your clan and everyone streaming." : "Sign in to Anvil to see your clips, your clan's and the best of everyone's.", "Sign in", signIn);
			return;
		}
		if (closed.getAsBoolean()) {
			empty("Recording isn't open yet", isLive ? "Live streams show here once Anvil opens recording." : "Clips show here once Anvil opens recording.", null, null);
			return;
		}
		if (src == null || exec == null) return;
		loading(4);
		load(my, null);
	}

	void more() {
		if (busy || next == null || src == null || exec == null || !signedIn.getAsBoolean() || closed.getAsBoolean()) return;
		busy = true;
		tail = skeleton();
		rows.add(tail);
		done();
		load(seq, next);
	}

	void load(int my, String cursor) {
		var q = query();
		var url = path + "?scope=" + scope + "&limit=" + PAGE + (q.isEmpty() ? "" : "&q=" + enc(q)) + (cursor == null ? "" : "&cursor=" + enc(cursor));
		exec.execute(() -> {
			Object[] a;
			try {
				a = src.get(url);
			} catch (IOException | RuntimeException e) {
				a = new Object[]{0, null};
			}
			var res = a;
			SwingUtilities.invokeLater(() -> got(my, cursor != null, (int) res[0], (JsonObject) res[1]));
		});
	}

	void got(int my, boolean append, int code, JsonObject o) {
		if (my != seq) return;
		busy = false;
		if (tail != null) {
			rows.remove(tail);
			tail = null;
		}
		if (code != 200 || o == null || !o.has("items") || !o.get("items").isJsonArray()) {
			if (append) {
				// A later page failed: the list stays; scrolling down tries again.
				done();
				return;
			}
			if (code == 401) empty("Sign in again", "Your Anvil sign-in ended on this PC.", "Sign in", signIn);
			else error(code == 429 ? "Too many at once. Try again in a minute." : code == 0 ? "Couldn't reach Anvil." : "Anvil couldn't load this just now.", this::reload);
			return;
		}
		var items = o.getAsJsonArray("items");
		next = o.get("next") != null && o.get("next").isJsonPrimitive() ? o.get("next").getAsString() : null;
		if (!append) rows.removeAll();
		for (var e : items) {
			if (!e.isJsonObject()) continue;
			var j = e.getAsJsonObject();
			rows.add(isLive ? row(live(j)) : row(clip(j)));
			rows.add(gap(4));
		}
		if (!append && rows.getComponentCount() == 0) nothing();
		done();
		// A short first page that doesn't fill the panel: the next one now.
		SwingUtilities.invokeLater(this::nearEnd);
	}

	/** An empty list, and the one thing to do about it. */
	void nothing() {
		var q = query();
		if (!q.isEmpty()) {
			empty("Nothing matches \"" + clip(q, 90, BOLD) + "\"", isLive ? "Try part of a name." : "Try fewer words, or a player's name.", "Clear search", () -> search.setText(""));
			return;
		}
		switch (scope) {
			case "clan":
				if (isLive) empty("Nobody in your clan is live", "When a clanmate goes live, they show up here.", "See everyone", () -> pick("everyone"));
				else empty("No clan clips yet", "Clips posted to your clan show up here.", "Explore public clips", () -> pick("explore"));
				break;
			case "following":
				empty("Nobody you follow is live", "Follow streamers on their live page on Anvil. They show up here when they go live.", "See everyone", () -> pick("everyone"));
				break;
			case "mine":
				empty("No clips yet", "Clips you save show up here, newest first.", "Open your clips on Anvil", () -> browse.accept("/profile"));
				break;
			case "explore":
				empty("No public clips yet", "Public clips from every clan show up here.", "Open Anvil", () -> browse.accept("/"));
				break;
			default:
				empty("Nobody's live right now", "When someone goes live, they show up here.", "Open Live on Anvil", () -> browse.accept("/live"));
		}
	}

	/** Near the end of the scrolled list: the next page. */
	void nearEnd() {
		if (!isShowing() || next == null || busy) return;
		var sp = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, this);
		if (sp == null) return;
		var bar = sp.getVerticalScrollBar();
		if (bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 120) more();
	}

	public void addNotify() {
		super.addNotify();
		var sp = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, this);
		if (sp != null) sp.getVerticalScrollBar().addAdjustmentListener(e -> nearEnd());
	}

	static String enc(String s) { return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8); }

	static Live live(JsonObject j) {
		return new Live(s(j, "name"), s(j, "activity"), j.has("viewers") && j.get("viewers").isJsonPrimitive() ? j.get("viewers").getAsInt() : 0, ms(s(j, "startedAt")), s(j, "url"));
	}

	static Clip clip(JsonObject j) {
		int sec = j.has("seconds") && j.get("seconds").isJsonPrimitive() ? j.get("seconds").getAsInt() : 0;
		return new Clip(s(j, "title"), s(j, "who"), ms(s(j, "at")), sec, "replay".equals(s(j, "kind")), s(j, "thumb"), s(j, "url"));
	}

	static String s(JsonObject j, String k) { return j.has(k) && j.get(k).isJsonPrimitive() ? j.get(k).getAsString() : null; }

	static long ms(String iso) {
		try {
			return iso == null ? 0 : Instant.parse(iso).toEpochMilli();
		} catch (RuntimeException e) {
			return 0;
		}
	}

	// ---- States ----

	void lives(List<Live> list) {
		rows.removeAll();
		for (var l : list) {
			rows.add(row(l));
			rows.add(gap(4));
		}
		done();
	}

	void clips(List<Clip> list, boolean more) {
		rows.removeAll();
		for (var c : list) {
			rows.add(row(c));
			rows.add(gap(4));
		}
		if (more) rows.add(skeleton());
		done();
	}

	void loading(int n) {
		rows.removeAll();
		for (int i = 0; i < n; i++) {
			rows.add(skeleton());
			rows.add(gap(4));
		}
		done();
	}

	/** Nothing to show: a title, a quieter line, and one action. */
	void empty(String title, String more, String action, Runnable act) {
		rows.removeAll();
		var c = card();
		c.setBorder(new EmptyBorder(14, 10, 14, 10));
		c.add(label(wrap(title, 140), BOLD, Color.WHITE));
		c.add(gap(3));
		c.add(label(wrap(more, 140), SMALL, MUTED));
		if (action != null) {
			c.add(gap(8));
			var b = btn(action, null, true);
			b.addActionListener(e -> act.run());
			c.add(full(b));
		}
		rows.add(c);
		done();
	}

	void error(String what, Runnable retry) {
		rows.removeAll();
		var r = round(new BorderLayout(6, 0), CARD, RED.darker());
		r.setBorder(new EmptyBorder(8, 8, 8, 8));
		r.add(new JLabel(mark("dot", RED)), BorderLayout.WEST);
		r.add(label(wrap(what, 100), SMALL, new Color(0xe0e0e0)), BorderLayout.CENTER);
		var again = btn("Retry", null, false);
		again.addActionListener(e -> retry.run());
		r.add(again, BorderLayout.EAST);
		rows.add(r);
		done();
	}

	void done() {
		rows.revalidate();
		rows.repaint();
	}

	// ---- Rows ----

	JPanel row(Live l) {
		var sub = l.activity != null ? l.activity : l.startedAt > 0 ? "Live for " + since(System.currentTimeMillis() - l.startedAt) : "Live now";
		return row(null, tile(l.name), l.name, sub, null, false, l.viewers + " watching", "Watch", l.url);
	}

	JPanel row(Clip c) {
		var when = c.at > 0 ? ago(System.currentTimeMillis() - c.at) : "";
		return row(c.thumb, tile(c.who == null ? "?" : c.who), c.title == null ? "A clip" : c.title, c.who + (when.isEmpty() ? "" : ", " + when), c.seconds > 0 ? len(c.seconds) : null, c.replay, null, null, c.url);
	}

	/** One row: still (or tile) left, title and a quiet line, then a badge line or an action. Hover lifts it, a press sinks it, focus rings it. */
	JPanel row(String thumb, Color accent, String title, String sub, String length, boolean replay, String meta, String action, String url) {
		var r = new JPanel(new BorderLayout(7, 0)) {
			boolean over, down;

			{
				addMouseListener(new MouseAdapter() {
					public void mouseEntered(MouseEvent e) { over = true; repaint(); }

					public void mouseExited(MouseEvent e) { over = down = false; repaint(); }

					public void mousePressed(MouseEvent e) { down = true; repaint(); }

					public void mouseReleased(MouseEvent e) {
						boolean was = down;
						down = false;
						repaint();
						if (was && over) go(url);
					}
				});
				addKeyListener(new KeyAdapter() {
					public void keyPressed(KeyEvent e) {
						if (e.getKeyCode() == KeyEvent.VK_ENTER || e.getKeyCode() == KeyEvent.VK_SPACE) go(url);
						else if (e.getKeyCode() == KeyEvent.VK_DOWN) transferFocus();
						else if (e.getKeyCode() == KeyEvent.VK_UP) transferFocusBackward();
					}
				});
				addFocusListener(new FocusAdapter() {
					public void focusGained(FocusEvent e) { repaint(); scrollRectToVisible(new Rectangle(getSize())); }

					public void focusLost(FocusEvent e) { repaint(); }
				});
			}

			public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

			protected void paintComponent(Graphics g) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(down ? PRESSED : over ? RAISED : CARD);
				g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
				if (isFocusOwner()) {
					g2.setColor(GOLD);
					g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
				}
				g2.dispose();
			}
		};
		r.setOpaque(false);
		r.setFocusable(true);
		r.setAlignmentX(LEFT_ALIGNMENT);
		r.setBorder(new EmptyBorder(5, 5, 5, 6));
		r.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		r.setToolTipText(meta != null ? "Watch on Anvil" : "Open on Anvil");
		var pic = new JLabel(still(thumb, accent, title, length, meta != null));
		r.add(pic, BorderLayout.WEST);
		if (thumb != null) want(thumb, pic);
		var text = column();
		// Titles, names and places come from the site (titles are typed by people): plain text, never HTML.
		text.add(plain(clip(title, action != null ? 92 : 118, BOLD), BOLD, Color.WHITE));
		text.add(gap(1));
		text.add(plain(clip(sub == null ? "" : sub, action != null ? 96 : 120, SMALL), SMALL, MUTED));
		text.add(gap(2));
		var line = fit(new FlowLayout(FlowLayout.LEFT, 0, 0));
		if (meta != null) {
			var m = plain(meta, SMALL, new Color(0xe0e0e0));
			m.setIcon(dot(RED));
			m.setIconTextGap(4);
			line.add(m);
		} else line.add(badge(replay ? "Replay" : "OBS", replay ? GOLD : BLUE));
		text.add(line);
		r.add(text, BorderLayout.CENTER);
		if (action != null) {
			var a = label(action, SMALL, GOLD);
			a.setVerticalAlignment(SwingConstants.CENTER);
			r.add(a, BorderLayout.EAST);
		}
		return r;
	}

	void go(String url) { if (url != null && url.startsWith("/")) browse.accept(url); }

	/** A row's still: drawn now if held, else fetched once (off the Swing thread) and the row repainted. */
	void want(String path, JComponent row) {
		synchronized (thumbs) {
			if (thumbs.containsKey(path) || fetching.contains(path)) return;
		}
		if (src == null || exec == null || !signedIn.getAsBoolean()) return;
		synchronized (thumbs) {
			if (!fetching.add(path)) return;
		}
		exec.execute(() -> {
			Image img = null;
			try {
				var b = src.image(path);
				if (b != null) img = decode(b);
			} catch (IOException | RuntimeException ignored) {
				// The tile stays.
			}
			var got = img;
			synchronized (thumbs) {
				fetching.remove(path);
				if (got != null) thumbs.put(path, got);
			}
			if (got != null) SwingUtilities.invokeLater(row::repaint);
		});
	}

	/** A picture no wider or taller than 1024 px (its header is read first, so a small file can't claim a huge canvas); else null. */
	static Image decode(byte[] b) throws IOException {
		try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
			var it = ImageIO.getImageReaders(in);
			if (!it.hasNext()) return null;
			var rd = it.next();
			try {
				rd.setInput(in);
				if (rd.getWidth(0) > 1024 || rd.getHeight(0) > 1024) return null;
				return rd.read(0);
			} finally {
				rd.dispose();
			}
		}
	}

	Image held(String path) {
		if (path == null) return null;
		synchronized (thumbs) {
			return thumbs.get(path);
		}
	}

	/** A 64x36 picture, painted each time: the still when held (scaled to fill), else an accent tile with the initial; length bottom right; LIVE top left. */
	Icon still(String path, Color accent, String name, String length, boolean live) {
		return new Icon() {
			public void paintIcon(Component c, Graphics gr, int x, int y) {
				var g = (Graphics2D) gr.create();
				g.translate(x, y);
				g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
				g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
				g.clip(new RoundRectangle2D.Float(0, 0, TW, TH, 6, 6));
				var img = held(path);
				if (img != null) g.drawImage(img, 0, 0, TW, TH, null);
				else {
					g.setPaint(new GradientPaint(0, 0, accent, TW, TH, accent.darker().darker()));
					g.fillRect(0, 0, TW, TH);
					g.setFont(BOLD);
					g.setColor(new Color(255, 255, 255, 200));
					var s = name == null || name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase();
					var fm = g.getFontMetrics();
					// Clear of the LIVE tag above or the length below.
					g.drawString(s, (TW - fm.stringWidth(s)) / 2f, (TH + fm.getAscent() - fm.getDescent()) / 2f + (live ? 4 : length != null ? -4 : 0));
				}
				g.setFont(SMALL);
				var fm = g.getFontMetrics();
				if (length != null) {
					int w = fm.stringWidth(length) + 6;
					g.setColor(new Color(0, 0, 0, 190));
					g.fillRoundRect(TW - w - 2, TH - 12, w, 10, 4, 4);
					g.setColor(Color.WHITE);
					g.drawString(length, TW - w + 1, TH - 4);
				}
				if (live) {
					g.setColor(RED);
					g.fillRoundRect(2, 2, fm.stringWidth("LIVE") + 6, 10, 4, 4);
					g.setColor(Color.WHITE);
					g.drawString("LIVE", 5, 10);
				}
				g.dispose();
			}

			public int getIconWidth() { return TW; }

			public int getIconHeight() { return TH; }
		};
	}

	// ---- Pieces ----

	static final Color BLUE = new Color(0x7fb3ff);

	/** A small tag: tinted fill, coloured text. */
	static JLabel badge(String text, Color c) {
		var l = new JLabel(text) {
			protected void paintComponent(Graphics g) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 45));
				g2.fillRoundRect(0, 0, getWidth(), getHeight(), 6, 6);
				g2.dispose();
				super.paintComponent(g);
			}
		};
		l.setFont(SMALL);
		l.setForeground(c);
		l.setBorder(new EmptyBorder(1, 5, 1, 5));
		return l;
	}

	static Icon dot(Color c) {
		return new Icon() {
			public void paintIcon(Component x, Graphics g, int a, int b) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(c);
				g2.fillOval(a, b + 2, 6, 6);
				g2.dispose();
			}

			public int getIconWidth() { return 6; }

			public int getIconHeight() { return 10; }
		};
	}

	/** A grey placeholder row while a page loads. */
	static JPanel skeleton() {
		var r = round(new BorderLayout(7, 0), CARD, null);
		r.setBorder(new EmptyBorder(5, 5, 5, 6));
		r.add(block(TW, TH), BorderLayout.WEST);
		var t = column();
		t.add(gap(2));
		t.add(block(96, 9));
		t.add(gap(6));
		t.add(block(70, 7));
		t.add(gap(6));
		t.add(block(36, 7));
		r.add(t, BorderLayout.CENTER);
		return r;
	}

	static JComponent block(int w, int h) {
		var b = new JComponent() {
			protected void paintComponent(Graphics g) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(RAISED);
				g2.fillRoundRect(0, 0, w, h, 6, 6);
				g2.dispose();
			}
		};
		var d = new Dimension(w, h);
		b.setPreferredSize(d);
		b.setMaximumSize(d);
		b.setMinimumSize(d);
		return left(b);
	}

	/** A scope chip: gold when on, a quiet outline when not (lighter on hover); Enter or Space picks it from the keyboard. */
	static JComponent chip(String text, boolean on, Runnable pick) {
		var l = new JLabel(text, SwingConstants.CENTER) {
			boolean over;

			protected void paintComponent(Graphics g) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(on ? GOLD : over ? RAISED : CARD);
				g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
				if (!on || isFocusOwner()) {
					g2.setColor(isFocusOwner() ? Color.WHITE : HOVER);
					g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, getHeight(), getHeight());
				}
				g2.dispose();
				super.paintComponent(g);
			}
		};
		l.setFont(on ? BOLD : SMALL);
		l.setForeground(on ? INK : new Color(0xd0d0d0));
		l.setBorder(new EmptyBorder(3, 6, 3, 6));
		l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		l.setFocusable(true);
		l.addMouseListener(new MouseAdapter() {
			public void mouseEntered(MouseEvent e) { l.over = true; l.repaint(); }

			public void mouseExited(MouseEvent e) { l.over = false; l.repaint(); }

			public void mouseClicked(MouseEvent e) { pick.run(); }
		});
		l.addKeyListener(new KeyAdapter() {
			public void keyPressed(KeyEvent e) { if (e.getKeyCode() == KeyEvent.VK_ENTER || e.getKeyCode() == KeyEvent.VK_SPACE) pick.run(); }
		});
		l.addFocusListener(new FocusAdapter() {
			public void focusGained(FocusEvent e) { l.repaint(); }

			public void focusLost(FocusEvent e) { l.repaint(); }
		});
		return l;
	}

	/** A rounded search box with a magnifier and a quiet hint while empty; gold edge while typing. */
	static JTextField field(String hint) {
		var f = new JTextField() {
			public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

			protected void paintComponent(Graphics g) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(CARD);
				g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
				g2.setColor(isFocusOwner() ? GOLD : HOVER);
				g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
				g2.setStroke(new BasicStroke(1.4f));
				g2.setColor(MUTED);
				int cy = getHeight() / 2;
				g2.drawOval(8, cy - 5, 8, 8);
				g2.drawLine(15, cy + 2, 18, cy + 5);
				if (getText().isEmpty()) {
					g2.setFont(SMALL);
					g2.setColor(FAINT);
					g2.drawString(hint, 25, cy + g2.getFontMetrics().getAscent() / 2 - 1);
				}
				g2.dispose();
				super.paintComponent(g);
			}
		};
		f.setOpaque(false);
		f.setFont(SMALL);
		f.setForeground(Color.WHITE);
		f.setCaretColor(Color.WHITE);
		f.setBorder(new EmptyBorder(5, 25, 5, 8));
		f.setToolTipText("Enter searches now, Esc clears, Down goes to the list");
		f.addFocusListener(new FocusAdapter() {
			public void focusGained(FocusEvent e) { f.repaint(); }

			public void focusLost(FocusEvent e) { f.repaint(); }
		});
		return left(f);
	}

	/** A steady accent per name. */
	static Color tile(String name) {
		Color[] c = {new Color(0x8a5a2b), new Color(0x2b6a8a), new Color(0x6a2b8a), new Color(0x2b8a5a), new Color(0x8a2b45), new Color(0x5a6a2b)};
		return c[Math.floorMod(Objects.hashCode(name), c.length)];
	}

	static String len(int s) { return s / 60 + ":" + String.format("%02d", s % 60); }

	/** "just now", "5 min ago", "2 h ago", "yesterday", "3 d ago", "2 w ago". */
	static String ago(long ms) {
		long m = Math.max(0, ms) / 60_000;
		if (m < 1) return "just now";
		if (m < 60) return m + " min ago";
		if (m < 24 * 60) return m / 60 + " h ago";
		long d = m / (24 * 60);
		return d == 1 ? "yesterday" : d < 7 ? d + " d ago" : d / 7 + " w ago";
	}

	/** "12m", "1h 5m". */
	static String since(long ms) {
		long m = Math.max(0, ms) / 60_000;
		return m < 60 ? m + "m" : m / 60 + "h " + m % 60 + "m";
	}

	/** Cut to fit px in that font, with an ellipsis. */
	static String clip(String s, int px, Font f) {
		var fm = new JLabel().getFontMetrics(f);
		if (fm.stringWidth(s) <= px) return s;
		while (s.length() > 1 && fm.stringWidth(s + "...") > px) s = s.substring(0, s.length() - 1);
		return s.trim() + "...";
	}
}
