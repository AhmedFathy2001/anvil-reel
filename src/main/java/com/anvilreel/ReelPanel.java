package com.anvilreel;

import static net.runelite.client.ui.ColorScheme.*;
import java.awt.*;
import java.awt.event.*;
import java.util.Objects;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicButtonUI;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.ImageUtil;

/**
 * Reel's side panel, in Anvil's panel look (its colours, fonts, rounded cards and buttons, gold section titles,
 * step rows): a status card, then Account, Recording and OBS clips. Every change comes through {@link #show}
 * and {@link #setup} on the Swing thread.
 */
class ReelPanel extends PluginPanel {
	static final Color GOLD = BRAND_ORANGE, CARD = DARKER_GRAY_COLOR, RAISED = new Color(0x3a3a3a), HOVER = new Color(0x474747), INK = new Color(0x1e1e1e),
		MUTED = new Color(0x9a9a9a), FAINT = new Color(0x666666), GREEN = new Color(0x6fdc6f), RED = new Color(0xe0533d),
		PRESSED = new Color(0x2c2c2c), LIGHT = new Color(0xe0e0e0);
	static final Font SMALL = FontManager.getRunescapeSmallFont(), REG = FontManager.getRunescapeFont(), BOLD = FontManager.getRunescapeBoldFont();

	final JLabel head = label("", REG, Color.WHITE), detail = label("", SMALL, MUTED), obsNote = label("", SMALL, MUTED);
	final JButton signIn = btn("", null, true), rec = btn("", "Record this session to your Anvil account", true),
		live = btn("", "Stream your game to Anvil as you play", false), hide = btn("", "Hide the game from your recording and stream for a moment (bank PIN, a private chat)", false);
	final JButton setUp = btn("Let Reel set it up", "Asks first, then turns on OBS's instant replay and makes it long enough for clips. Your other scenes stay as they are.", true),
		testClip = btn("Save a test clip", null, false), savePw = btn("Save", "Kept in Reel's settings, hidden", true);
	final JPasswordField pw = new JPasswordField();
	final JPanel pwRow = fit(new BorderLayout(4, 0)), steps = column(), obsCard = card();
	final JLabel link = label("Open the steps on Anvil", SMALL, GOLD);
	Object shown;

	final JLabel pill = new JLabel(), who = plain("", BOLD, Color.WHITE), whoNote = label("Signed in", SMALL, MUTED), avatar = new JLabel(),
		liveLine = label("", BOLD, Color.WHITE);
	final JButton openLive = btn("Open my live", "Your live page on Anvil", true), copyLive = btn("Copy link", "Copy your live page's address", false);
	final JPanel account = fit(new BorderLayout(7, 0)), signedOut = card(), liveCard = round(null, CARD, RED.darker()), tabs = fit(new GridLayout(1, 3, 2, 0)), me = column();
	final ReelBrowse lives = new ReelBrowse(true, "Search streamers", new String[][]{{"everyone", "All"}, {"following", "Following"}, {"clan", "My clan"}}),
		clipsTab = new ReelBrowse(false, "Search clips or players", new String[][]{{"mine", "Mine"}, {"clan", "My clan"}, {"explore", "Explore"}});
	final JPanel tipCard = round(new BorderLayout(6, 0), CARD, null), saved = column(), askCard = card();
	final JLabel askText = label("", SMALL, LIGHT);
	Object savedShown;
	final JLabel tipText = label("", SMALL, LIGHT);
	/** Ticks the LIVE pill and the live card once a second while live. */
	final javax.swing.Timer clock = new javax.swing.Timer(1000, e -> tickLive());
	String tab = "Me", tipUrl, tipShown, shownName;
	boolean pillLive, signedInNow, closedNow;
	/** When live began (epoch ms; 0: not live), and who's watching (from the site, every half minute). */
	long liveSince;
	int watching;
	ReelPlugin plugin;

	ReelPanel(ReelPlugin p) {
		plugin = p;
		setBorder(new EmptyBorder(10, 10, 10, 10));
		setLayout(new BorderLayout());
		var all = column();
		var title = label("Anvil Reel", BOLD, GOLD);
		title.setIcon(new ImageIcon(ImageUtil.resizeImage(ImageUtil.loadImageResource(getClass(), "icon.png"), 16, 16)));
		title.setIconTextGap(6);
		var top = fit(new BorderLayout());
		top.add(title, BorderLayout.WEST);
		pill.setFont(SMALL);
		pill.setBorder(new EmptyBorder(2, 7, 2, 7));
		pill.setUI(new javax.swing.plaf.basic.BasicLabelUI() {
			public void paint(Graphics g, JComponent c) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(pill.getBackground());
				g2.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), c.getHeight(), c.getHeight());
				g2.dispose();
				super.paint(g, c);
			}
		});
		pill.addMouseListener(new MouseAdapter() {
			public void mouseClicked(MouseEvent e) { if (pillLive && p != null) p.openLive(); }
		});
		top.add(pill, BorderLayout.EAST);
		all.add(top);
		all.add(gap(10));
		all.add(tabs);
		all.add(gap(10));
		all.add(me);
		all.add(left(lives));
		all.add(left(clipsTab));
		tab("Me");

		var status = card();
		status.add(head);
		status.add(detail);
		me.add(status);
		me.add(gap(8));

		// Signed in: a compact line (avatar, name, sign out); signed out: a card that asks.
		avatar.setPreferredSize(new Dimension(28, 28));
		account(null);
		account.add(avatar, BorderLayout.WEST);
		var names = column();
		names.add(gap(1));
		names.add(who);
		names.add(whoNote);
		account.add(names, BorderLayout.CENTER);
		var out = label("Sign out", SMALL, MUTED);
		out.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		out.setToolTipText("Sign this client out of Anvil");
		out.addMouseListener(new MouseAdapter() {
			public void mouseClicked(MouseEvent e) { p.signInOrOut(); }
		});
		account.add(out, BorderLayout.EAST);
		me.add(account);
		signedOut.add(label("Not signed in", BOLD, Color.WHITE));
		signedOut.add(gap(2));
		signedOut.add(label(wrap("Sign in to keep your clips, go live and take your settings from Anvil.", 160), SMALL, MUTED));
		signedOut.add(gap(8));
		signedOut.add(full(signIn));
		me.add(signedOut);

		// Discover: one small line from Anvil (the site picks it), gone for good with its ×.
		var tipHead = label("Discover", BOLD, GOLD);
		var tipBody = column();
		tipBody.add(tipHead);
		tipBody.add(tipText);
		tipCard.setBorder(new EmptyBorder(6, 8, 6, 6));
		tipCard.add(tipBody, BorderLayout.CENTER);
		var x = label("\u00d7", BOLD, MUTED);
		x.setVerticalAlignment(SwingConstants.TOP);
		x.setToolTipText("Hide this tip");
		x.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		x.addMouseListener(new MouseAdapter() {
			public void mouseEntered(MouseEvent e) { x.setForeground(Color.WHITE); }

			public void mouseExited(MouseEvent e) { x.setForeground(MUTED); }

			public void mouseClicked(MouseEvent e) {
				tipCard.setVisible(false);
				if (p != null && tipShown != null) p.tipHidden(tipShown);
			}
		});
		tipCard.add(x, BorderLayout.EAST);
		tipText.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		tipText.addMouseListener(new MouseAdapter() {
			public void mouseEntered(MouseEvent e) { tipText.setForeground(GOLD); }

			public void mouseExited(MouseEvent e) { tipText.setForeground(LIGHT); }

			public void mouseClicked(MouseEvent e) { if (p != null && tipUrl != null) p.openSite(tipUrl); }
		});
		tipCard.setVisible(false);
		me.add(gap(8));
		me.add(tipCard);

		// Live: how long and who's watching, your page, its link.
		liveCard.setLayout(new BoxLayout(liveCard, BoxLayout.Y_AXIS));
		liveCard.setBorder(new EmptyBorder(8, 8, 8, 8));
		liveCard.add(liveLine);
		liveCard.add(gap(6));
		var two0 = fit(new BorderLayout(6, 0));
		two0.add(openLive, BorderLayout.CENTER);
		two0.add(copyLive, BorderLayout.EAST);
		liveCard.add(two0);
		me.add(gap(8));
		me.add(liveCard);

		me.add(section("Recording"));
		me.add(full(rec));
		me.add(gap(6));
		var two = fit(new GridLayout(1, 2, 6, 0));
		two.add(live);
		two.add(hide);
		me.add(two);
		openLive.addActionListener(e -> p.openLive());
		copyLive.addActionListener(e -> p.copyLive());

		// Signed in with recordings kept signed out: Upload or Keep on PC (nothing goes up without Upload).
		var up = btn("Upload", "Upload them to your Anvil account", true);
		var keep = btn("Keep on PC", "Leave them under Saved on this PC, to export or delete", false);
		var del = btn("Delete", "Delete them from this PC", false);
		up.addActionListener(e -> p.uploadPending());
		keep.addActionListener(e -> p.keepPending());
		del.addActionListener(e -> p.deletePending());
		var two1 = fit(new GridLayout(1, 2, 6, 0));
		two1.add(keep);
		two1.add(del);
		askCard.add(askText);
		askCard.add(gap(6));
		askCard.add(full(up));
		askCard.add(gap(4));
		askCard.add(two1);
		askCard.setVisible(false);
		me.add(gap(8));
		me.add(askCard);
		me.add(saved);

		me.add(section("OBS clips"));
		me.add(obsNote);
		obsCard.add(steps);
		me.add(obsCard);
		me.add(gap(6));
		link.setToolTipText("The same steps on anvilosrs.com, ticking as you go: handy on a second screen");
		link.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		link.addMouseListener(new MouseAdapter() {
			public void mouseClicked(MouseEvent e) { p.obsSteps(); }
		});
		me.add(link);
		add(all, BorderLayout.NORTH);

		pw.setBackground(RAISED);
		pw.setForeground(Color.WHITE);
		pw.setCaretColor(Color.WHITE);
		pw.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(HOVER), new EmptyBorder(3, 5, 3, 5)));
		pw.setToolTipText("In OBS: Tools, WebSocket Server Settings, Show Connect Info, copy the Server Password");
		pwRow.add(pw, BorderLayout.CENTER);
		pwRow.add(savePw, BorderLayout.EAST);

		signIn.addActionListener(e -> p.signInOrOut());
		rec.addActionListener(e -> p.recSet(!p.recording()));
		live.addActionListener(e -> p.liveSet(!p.living()));
		hide.addActionListener(e -> p.brb());
		savePw.addActionListener(e -> {
			p.obsPassword(new String(pw.getPassword()));
			pw.setText("");
		});
		setUp.addActionListener(e -> p.obsSetUp());
		testClip.addActionListener(e -> p.obsTest());
		for (var b : new ReelBrowse[]{lives, clipsTab}) {
			b.signedIn = () -> signedInNow;
			b.closed = () -> closedNow;
			if (p == null) continue;
			b.src = p.browseSource();
			b.exec = p.browseExec;
			b.signIn = p::signInOrOut;
			b.browse = p::openSite;
		}
	}

	/** Me, Live or Clips: the segmented control under the header picks one. */
	void tab(String t) {
		tab = t;
		tabs.removeAll();
		for (var n : new String[]{"Me", "Live", "Clips"}) {
			var on = n.equals(t);
			var l = new JLabel(n, SwingConstants.CENTER) {
				protected void paintComponent(Graphics g) {
					var g2 = (Graphics2D) g.create();
					g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
					g2.setColor(on ? RAISED : CARD);
					g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
					if (on) {
						g2.setColor(GOLD);
						g2.fillRoundRect(getWidth() / 2 - 10, getHeight() - 3, 20, 2, 2, 2);
					}
					g2.dispose();
					super.paintComponent(g);
				}
			};
			l.setFont(on ? BOLD : SMALL);
			l.setForeground(on ? GOLD : MUTED);
			l.setBorder(new EmptyBorder(5, 0, 6, 0));
			l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			l.addMouseListener(new MouseAdapter() {
				public void mouseClicked(MouseEvent e) { tab(n); }
			});
			tabs.add(l);
		}
		me.setVisible(t.equals("Me"));
		lives.setVisible(t.equals("Live"));
		clipsTab.setVisible(t.equals("Clips"));
		revalidate();
		repaint();
		if (t.equals("Live")) lives.shown();
		if (t.equals("Clips")) clipsTab.shown();
		if (plugin != null) plugin.tabChosen(t);
	}

	/** Live from `since` (epoch ms; 0: not live): the pill and the live card tick each second. */
	void liveSince(long since) {
		liveSince = since;
		if (since > 0) {
			tickLive();
			clock.start();
		} else clock.stop();
	}

	void watching(int n) { watching = n; }

	void tickLive() {
		if (liveSince <= 0) return;
		long s = Math.max(0, System.currentTimeMillis() - liveSince) / 1000;
		var t = String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
		pill("LIVE " + t, true, false);
		liveInfo(t, watching);
	}

	/** The played character's name on the account line, and whether live began (epoch ms; 0: not live). Any thread. */
	void me(String name, long live) {
		SwingUtilities.invokeLater(() -> {
			if (!Objects.equals(name, shownName)) {
				shownName = name;
				account(name);
			}
			if (live != liveSince) liveSince(live);
		});
	}

	/** The Discover line, or none (null text). */
	void tip(String text, String url) {
		tipShown = text;
		tipUrl = url;
		tipText.setText(text == null ? "" : wrap(text, 128));
		tipCard.setVisible(text != null);
		revalidate();
	}

	/** The header's pill: LIVE and its time (red, opens your live page), REC, or Not signed in. */
	void pill(String text, boolean liveNow, boolean recNow) {
		pillLive = liveNow;
		pill.setText(text);
		pill.setIcon(liveNow || recNow ? ReelBrowse.dot(liveNow ? Color.WHITE : RED.brighter()) : null);
		pill.setIconTextGap(4);
		pill.setBackground(liveNow ? RED : recNow ? new Color(0x4a2420) : CARD);
		pill.setForeground(liveNow ? Color.WHITE : recNow ? RED.brighter() : MUTED);
		pill.setFont(liveNow || recNow ? BOLD : SMALL);
		pill.setCursor(liveNow ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : null);
		pill.setToolTipText(liveNow ? "Open your live page on Anvil" : null);
	}

	/** The account line: your name and an initial in a gold ring. */
	void account(String name) {
		boolean none = name == null || name.isEmpty();
		// Not logged in to the game yet: the account, and where the character's name will be.
		who.setText(none ? "Signed in" : name);
		whoNote.setText(none ? "Log in to the game" : "Signed in");
		var s = none ? "A" : name.substring(0, 1).toUpperCase();
		avatar.setIcon(new Icon() {
			public void paintIcon(Component c, Graphics g, int x, int y) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(RAISED);
				g2.fillOval(x, y, 28, 28);
				g2.setColor(GOLD);
				g2.setStroke(new BasicStroke(1.5f));
				g2.drawOval(x + 1, y + 1, 26, 26);
				g2.setFont(BOLD);
				var fm = g2.getFontMetrics();
				g2.drawString(s, x + (28 - fm.stringWidth(s)) / 2f, y + (28 + fm.getAscent() - fm.getDescent()) / 2f);
				g2.dispose();
			}

			public int getIconWidth() { return 28; }

			public int getIconHeight() { return 28; }
		});
	}

	/** While live: the time and who's watching, in the Me tab's live card. */
	void liveInfo(String time, int watching) {
		liveLine.setText("<html>Live " + time + "&nbsp;&nbsp;<font color='#9a9a9a'>" + watching + " watching</font></html>");
		liveLine.setIcon(ReelBrowse.dot(RED));
		liveLine.setIconTextGap(5);
	}

	// ---- The look: a handful of helpers, Anvil's colours ----

	static JLabel label(String text, Font f, Color c) {
		var l = new JLabel(text);
		l.setFont(f);
		l.setForeground(c);
		return left(l);
	}

	static <T extends JComponent> T left(T c) {
		c.setAlignmentX(LEFT_ALIGNMENT);
		return c;
	}

	static Component gap(int h) { return Box.createVerticalStrut(h); }

	static JPanel column() {
		var p = new JPanel();
		p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
		p.setOpaque(false);
		return left(p);
	}

	/** A rounded panel: {@code fill}, and a 1px {@code edge} when not null. */
	static JPanel round(LayoutManager l, Color fill, Color edge) {
		var p = new JPanel(l) {
			// Full width in a column, as tall as it needs.
			public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

			protected void paintComponent(Graphics g) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				if (fill != null) {
					g2.setColor(fill);
					g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
				}
				if (edge != null) {
					g2.setColor(edge);
					g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
				}
				g2.dispose();
			}
		};
		p.setOpaque(false);
		return left(p);
	}

	/** Anvil's card: the darker surface, rounded, an 8px inset. */
	static JPanel card() {
		var p = round(null, CARD, null);
		p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
		p.setBorder(new EmptyBorder(8, 8, 8, 8));
		return p;
	}

	/** A section title: the gold bar on its left, the name in bold gold. */
	static JComponent section(String name) {
		var l = label(name, BOLD, GOLD);
		l.setIcon(new Icon() {
			public void paintIcon(Component c, Graphics g, int x, int y) {
				g.setColor(GOLD);
				g.fillRoundRect(x, y, 3, 12, 2, 2);
			}

			public int getIconWidth() { return 3; }

			public int getIconHeight() { return 12; }
		});
		l.setIconTextGap(6);
		l.setBorder(new EmptyBorder(12, 0, 6, 0));
		return l;
	}

	/**
	 * Anvil's button, as its own panel draws one: a raised grey row (primary: bold gold text and a gold edge, the rest
	 * light text); a step lighter on hover, a step darker pressed, a white edge with keyboard focus.
	 */
	static JButton btn(String text, String tip, boolean primary) {
		var b = new JButton(text);
		b.setUI(new BasicButtonUI() {
			public void paint(Graphics g, JComponent c) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				var m = b.getModel();
				g2.setColor(!c.isEnabled() ? CARD : m.isPressed() && m.isArmed() ? PRESSED : m.isRollover() ? HOVER : RAISED);
				g2.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), 8, 8);
				var edge = !c.isEnabled() ? null : b.isFocusOwner() ? Color.WHITE : primary ? new Color(GOLD.getRed(), GOLD.getGreen(), GOLD.getBlue(), 110) : null;
				if (edge != null) {
					g2.setColor(edge);
					g2.drawRoundRect(0, 0, c.getWidth() - 1, c.getHeight() - 1, 8, 8);
				}
				g2.dispose();
				super.paint(g, c);
			}

			// Disabled: plain faint text, not Swing's embossed look.
			protected void paintText(Graphics g, AbstractButton a, Rectangle r, String t) {
				g.setColor(a.isEnabled() ? a.getForeground() : FAINT);
				javax.swing.plaf.basic.BasicGraphicsUtils.drawString(g, t, -1, r.x, r.y + g.getFontMetrics().getAscent());
			}
		});
		// After the UI: installing one resets a font it thinks is the look and feel's own.
		b.setToolTipText(tip);
		b.setFocusPainted(false);
		b.setContentAreaFilled(false);
		b.setBorder(new EmptyBorder(5, 10, 5, 10));
		b.setFont(primary ? BOLD : SMALL);
		b.setForeground(primary ? GOLD : LIGHT);
		b.setBackground(RAISED);
		b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		b.setRolloverEnabled(true);
		return b;
	}

	static JPanel full(JButton b) {
		var p = fit(new GridLayout(1, 1));
		p.add(b);
		return p;
	}

	/** A transparent row as wide as the column and as tall as its contents are now (they change after it's built). */
	static JPanel fit(LayoutManager l) {
		var p = new JPanel(l) {
			public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
		};
		p.setOpaque(false);
		return left(p);
	}

	/** A step's mark: done (green, ticked), now (an orange ring round a cross), todo (a grey ring); "dot" a plain status dot. */
	static Icon mark(String kind, Color dot) {
		return new Icon() {
			public void paintIcon(Component c, Graphics g, int x, int y) {
				var g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.translate(x, y);
				g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
				switch (kind) {
					case "done":
						g2.setColor(GREEN);
						g2.fillOval(1, 1, 14, 14);
						g2.setColor(CARD);
						g2.drawPolyline(new int[]{4, 7, 12}, new int[]{8, 11, 5}, 3);
						break;
					case "now":
						g2.setColor(new Color(0x40000000 | GOLD.getRGB() & 0xffffff, true));
						g2.fillOval(0, 0, 16, 16);
						g2.setColor(GOLD);
						g2.drawOval(1, 1, 14, 14);
						g2.drawLine(5, 5, 11, 11);
						g2.drawLine(11, 5, 5, 11);
						break;
					case "dot":
						g2.setColor(dot);
						g2.fillOval(4, 4, 8, 8);
						break;
					default:
						g2.setColor(FAINT);
						g2.drawOval(3, 3, 10, 10);
				}
				g2.dispose();
			}

			public int getIconWidth() { return 16; }

			public int getIconHeight() { return 16; }
		};
	}

	/** Wrapped to the panel's width. */
	static String wrap(String s) { return wrap(s, 150); }

	/** Wrapped as HTML, with the text escaped: no tag from a title, a name or a path ever renders (or fetches anything). */
	static String wrap(String s, int px) { return "<html><body style='width:" + px + "px'>" + esc(s) + "</body></html>"; }

	static String esc(String s) { return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

	/** A label for text from the site or a person (a name, a title): shown as typed, never as HTML. */
	static JLabel plain(String text, Font f, Color c) {
		var l = label(text, f, c);
		l.putClientProperty("html.disable", Boolean.TRUE);
		return l;
	}

	// ---- What it shows ----

	/** The status card (a coloured dot and a headline, a quieter line under it), the buttons' labels, OBS's note. */
	/** Anvil's recording isn't open (the site's switch): the Live and Clips tabs say so and ask nothing. */
	void closed(boolean c) {
		SwingUtilities.invokeLater(() -> {
			if (c == closedNow) return;
			closedNow = c;
			for (var b : new ReelBrowse[]{lives, clipsTab}) b.reset();
		});
	}

	void show(String headline, Color dot, String more, boolean in, boolean canRec, boolean can, boolean recording, boolean living, boolean hidden, String obsLine) {
		SwingUtilities.invokeLater(() -> {
			head.setText(headline);
			head.setIcon(mark("dot", dot));
			detail.setText(more == null || more.isEmpty() ? "" : wrap(more));
			detail.setVisible(more != null && !more.isEmpty());
			if (in != signedInNow) {
				signedInNow = in;
				for (var b : new ReelBrowse[]{lives, clipsTab}) {
					if (in && !b.isLive && !b.loaded) b.scope = "mine";
					b.chips();
					b.reset();
				}
			}
			account.setVisible(in);
			signedOut.setVisible(!in);
			liveCard.setVisible(living);
			if (!living) {
				liveSince(0);
				pill(in ? recording ? "REC" : "Signed in" : "Not signed in", false, recording);
			}
			signIn.setText(in ? "Sign out" : "Sign in with Discord");
			signIn.setToolTipText(in ? "Sign this client out of Anvil" : "Opens Anvil in your browser to link this client. Signed in, Reel takes every setting from your Anvil settings.");
			signIn.setFont(in ? SMALL : BOLD);
			signIn.setForeground(in ? LIGHT : GOLD);
			rec.setText(recording ? "Stop recording" : "Start recording");
			live.setText(living ? "End live" : "Go live");
			hide.setText(hidden ? "Show screen" : "Hide screen");
			rec.setEnabled(canRec);
			live.setEnabled(can);
			hide.setEnabled(recording || living);
			obsNote.setText(obsLine == null || obsLine.isEmpty() ? "" : wrap(obsLine));
			obsNote.setVisible(obsLine != null && !obsLine.isEmpty());
		});
	}

	/**
	 * OBS clips: a row per step (done dim with a tick, the current one raised with an orange edge, a cross, what's wrong and
	 * its one action inside, the rest muted with an empty ring). Once ready: one green row, the buffer's length and the test.
	 */
	void setup(ObsSetup.State s, int bufferSec, String tested) {
		var key = java.util.List.of(s, bufferSec, Objects.toString(tested));
		if (key.equals(shown)) return;
		shown = key;
		SwingUtilities.invokeLater(() -> {
			steps.removeAll();
			if (s == ObsSetup.State.READY) {
				var r = row("done", ObsSetup.line(s, bufferSec), Color.WHITE, false);
				testClip.setText("Save a test clip");
				testClip.setToolTipText("Saves your whole buffer" + (bufferSec > 0 ? " (" + bufferSec + " s)" : "") + " now and shows where OBS put it");
				body(r).add(gap(4));
				body(r).add(full(testClip));
				if (tested != null) body(r).add(label(wrap("Saved to " + tested), SMALL, MUTED));
				steps.add(r);
			} else {
				var marks = ObsSetup.marks(s);
				for (int i = 0; i < marks.length; i++) {
					var m = marks[i];
					var r = row(m == ObsSetup.Mark.DONE ? "done" : m == ObsSetup.Mark.NOW ? "now" : "todo", ObsSetup.STEPS[i][0], m == ObsSetup.Mark.NOW ? Color.WHITE : m == ObsSetup.Mark.DONE ? MUTED : FAINT, m == ObsSetup.Mark.NOW);
					if (m == ObsSetup.Mark.NOW) {
						var why = label(wrap(ObsSetup.PROBLEMS[i], 118), SMALL, GOLD);
						why.setToolTipText(wrap(ObsSetup.STEPS[i][1]));
						body(r).add(why);
						var act = s == ObsSetup.State.BAD_PASSWORD ? pwRow : s == ObsSetup.State.NO_BUFFER ? full(setUp) : null;
						if (act != null) {
							body(r).add(gap(4));
							body(r).add(act);
						}
					}
					if (i > 0) steps.add(gap(4));
					steps.add(r);
				}
			}
			link.setVisible(s != ObsSetup.State.READY);
			revalidate();
			repaint();
		});
	}

	/** The upload ask's line, or null to hide it. */
	void ask(String line) {
		SwingUtilities.invokeLater(() -> {
			if (line != null) askText.setText(wrap(line));
			askCard.setVisible(line != null);
			revalidate();
			repaint();
		});
	}

	/**
	 * Saved on this PC: a row per recording kept here ({recAt, its line}), each with Export (one .anvilreel file to
	 * upload on Anvil's Replays page) and Delete. Hidden when none.
	 */
	void saved(java.util.List<Object[]> rows) {
		var key = rows.stream().map(r -> r[0] + " " + r[1]).collect(java.util.stream.Collectors.toList());
		SwingUtilities.invokeLater(() -> {
			if (key.equals(savedShown)) return;
			savedShown = key;
			saved.removeAll();
			if (!rows.isEmpty()) saved.add(section("Saved on this PC"));
			for (var r : rows) {
				saved.add(plain((String) r[1], SMALL, LIGHT));
				saved.add(gap(2));
				var row = fit(new GridLayout(1, 2, 6, 0));
				var b = btn("Export", "Save this recording as one file, to upload on Anvil's Replays page", false);
				b.addActionListener(e -> { if (plugin != null) plugin.exportRecording((Long) r[0], (String) r[2]); });
				var d = btn("Delete", "Delete this recording from this PC", false);
				d.addActionListener(e -> { if (plugin != null) plugin.deleteRecording((Long) r[0]); });
				row.add(b);
				row.add(d);
				saved.add(row);
				saved.add(gap(4));
			}
			revalidate();
			repaint();
		});
	}

	/** A step row: its mark on the left, its title, and a body for what goes under it. */
	static JPanel row(String kind, String title, Color ink, boolean current) {
		var r = round(new BorderLayout(6, 0), current ? RAISED : null, current ? GOLD : null);
		r.setBorder(new EmptyBorder(5, 5, 5, 5));
		var icon = new JLabel(mark(kind, null));
		icon.setVerticalAlignment(SwingConstants.TOP);
		r.add(icon, BorderLayout.WEST);
		var b = column();
		b.add(label(wrap(title, 125), current ? BOLD : SMALL, ink));
		r.add(b, BorderLayout.CENTER);
		return r;
	}

	static JPanel body(JPanel row) { return (JPanel) ((BorderLayout) row.getLayout()).getLayoutComponent(BorderLayout.CENTER); }
}
