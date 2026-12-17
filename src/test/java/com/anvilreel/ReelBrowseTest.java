package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.*;
import java.io.IOException;
import java.util.*;
import javax.swing.*;
import org.junit.Test;

/** The Live and Clips tabs: what is asked (and when nothing may be), what a page turns into, stale answers dropped. */
public class ReelBrowseTest {
	static final String[][] LIVE = {{"everyone", "Everyone"}, {"following", "Following"}, {"clan", "My clan"}};

	/** A site that records what it was asked and answers from `answer`. */
	static class Site implements ReelBrowse.Source {
		final List<String> asked = new ArrayList<>();
		Object[] answer = {200, new JsonParser().parse("{\"items\":[],\"next\":null}").getAsJsonObject()};

		public Object[] get(String path) throws IOException {
			asked.add(path);
			if (answer == null) throw new IOException("down");
			return answer;
		}

		public byte[] image(String path) { return null; }
	}

	static ReelBrowse tab(Site site, boolean in) {
		var b = new ReelBrowse(true, "Search", LIVE);
		b.src = site;
		b.exec = Runnable::run;
		b.signedIn = () -> in;
		return b;
	}

	static void flush() throws Exception { SwingUtilities.invokeAndWait(() -> {}); }

	static String text(java.awt.Container c) {
		var sb = new StringBuilder();
		for (var k : c.getComponents()) {
			if (k instanceof JLabel) sb.append(((JLabel) k).getText()).append('|');
			if (k instanceof AbstractButton) sb.append(((AbstractButton) k).getText()).append('|');
			if (k instanceof java.awt.Container) sb.append(text((java.awt.Container) k));
		}
		return sb.toString();
	}

	@Test public void signedOutEveryScopeOnlyOffersSignInAndAsksNothing() throws Exception {
		var site = new Site();
		var b = tab(site, false);
		SwingUtilities.invokeAndWait(b::reload);
		assertTrue(text(b.rows).contains("Sign in"));
		assertFalse("no public browse button", text(b.rows).contains("Show live streams"));
		SwingUtilities.invokeAndWait(() -> b.pick("clan"));
		SwingUtilities.invokeAndWait(() -> {
			b.search.setText("zez");
			b.debounce.stop();
			b.reload();
			b.next = "5.6";
			b.more();
			b.want("/api/reel/clips/1/thumb", b.rows);
		});
		flush();
		assertTrue("not a single request signed out: " + site.asked, site.asked.isEmpty());
	}

	@Test public void aSearchIsEncodedAndAPageBecomesRows() throws Exception {
		var site = new Site();
		site.answer = new Object[]{200, new JsonParser().parse("{\"items\":[{\"name\":\"Zezima\",\"activity\":\"Zulrah\",\"viewers\":12,\"startedAt\":\"2026-12-13T10:00:00Z\",\"url\":\"/live/k\"}],\"next\":\"5.6\"}").getAsJsonObject()};
		var b = tab(site, true);
		SwingUtilities.invokeAndWait(() -> {
			b.search.setText("zez a&b");
			b.debounce.stop();
			b.reload();
		});
		flush();
		assertEquals("/api/reel/live?scope=everyone&limit=15&q=zez+a%26b", site.asked.get(0));
		var t = text(b.rows);
		assertTrue(t, t.contains("Zezima") && t.contains("Zulrah") && t.contains("12 watching"));
		assertEquals("5.6", b.next);
	}

	@Test public void emptyErrorAndSignInEndedEachHaveOneAction() throws Exception {
		var site = new Site();
		var b = tab(site, true);
		SwingUtilities.invokeAndWait(b::reload);
		flush();
		assertTrue(text(b.rows).contains("Open Live on Anvil"));
		site.answer = null;
		SwingUtilities.invokeAndWait(b::reload);
		flush();
		assertTrue(text(b.rows).contains("Couldn't reach Anvil") && text(b.rows).contains("Retry"));
		site.answer = new Object[]{401, null};
		SwingUtilities.invokeAndWait(b::reload);
		flush();
		assertTrue(text(b.rows).contains("Sign in again"));
	}

	@Test public void anAnswerToAnOlderQuestionIsDropped() throws Exception {
		var site = new Site();
		var held = new ArrayList<Runnable>();
		var b = tab(site, true);
		b.exec = held::add;
		SwingUtilities.invokeAndWait(b::reload);
		SwingUtilities.invokeAndWait(() -> b.pick("clan"));
		site.answer = new Object[]{200, new JsonParser().parse("{\"items\":[{\"name\":\"Old\"}],\"next\":null}").getAsJsonObject()};
		held.get(0).run();
		flush();
		assertFalse("the everyone page came after clan was picked", text(b.rows).contains("Old"));
	}

	@Test public void timesReadLikeAPerson() {
		assertEquals("just now", ReelBrowse.ago(20_000));
		assertEquals("5 min ago", ReelBrowse.ago(5 * 60_000));
		assertEquals("2 h ago", ReelBrowse.ago(2 * 3_600_000));
		assertEquals("yesterday", ReelBrowse.ago(30 * 3_600_000L));
		assertEquals("3 d ago", ReelBrowse.ago(3 * 86_400_000L));
		assertEquals("2 w ago", ReelBrowse.ago(15 * 86_400_000L));
		assertEquals("1h 5m", ReelBrowse.since(65 * 60_000));
		assertEquals("1:05", ReelBrowse.len(65));
		assertEquals(0, ReelBrowse.ms("not a time"));
	}

	static List<JLabel> labels(java.awt.Container c, List<JLabel> out) {
		for (var k : c.getComponents()) {
			if (k instanceof JLabel) out.add((JLabel) k);
			if (k instanceof java.awt.Container) labels((java.awt.Container) k, out);
		}
		return out;
	}

	/** A title (people type them) or a name that is HTML never renders as HTML: Swing would fetch an <img src=...>. */
	@Test public void htmlFromTheSiteIsShownAsTextNeverRendered() throws Exception {
		var evil = "<html><img src=http://127.0.0.1:9/x.png>";
		var site = new Site();
		site.answer = new Object[]{200, new JsonParser().parse("{\"items\":[{\"name\":\"" + evil + "\",\"activity\":\"" + evil + "\",\"viewers\":1,\"url\":\"/live/k\"}]}").getAsJsonObject()};
		var b = tab(site, true);
		SwingUtilities.invokeAndWait(b::reload);
		flush();
		int seen = 0;
		for (var l : labels(b.rows, new ArrayList<>())) {
			var t = l.getText();
			if (t == null || !t.contains("img")) continue;
			seen++;
			assertEquals("rendered as text: " + t, Boolean.TRUE, l.getClientProperty("html.disable"));
		}
		assertTrue(seen >= 2);
		// Wrapped text (a search echoed back, the Discover tip) is escaped inside our own HTML.
		assertEquals("<html><body style='width:100px'>&lt;html&gt;&lt;img src=x&gt; &amp;</body></html>", ReelPanel.wrap("<html><img src=x> &", 100));
		var p = new ReelPanel(null);
		SwingUtilities.invokeAndWait(() -> p.tip(evil, "/"));
		assertFalse(p.tipText.getText().contains("<img"));
		SwingUtilities.invokeAndWait(() -> p.account(evil));
		assertEquals(Boolean.TRUE, p.who.getClientProperty("html.disable"));
	}

	@Test public void followingAsksItsScopeAndSaysWhenNobodyIsLive() throws Exception {
		var site = new Site();
		var b = tab(site, true);
		SwingUtilities.invokeAndWait(() -> b.pick("following"));
		flush();
		assertEquals("/api/reel/live?scope=following&limit=15", site.asked.get(site.asked.size() - 1));
		assertTrue(text(b.rows).contains("Nobody you follow is live"));
		assertTrue(text(b.chips).contains("Following"));
	}
}
