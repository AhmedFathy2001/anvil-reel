package com.anvilreel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Only a site-relative path from the site's reply ever becomes a link that is opened. */
public class SitePathTest {
	@Test
	public void goodPaths() {
		assertEquals("/live/abc", ReelApi.sitePath("/live/abc"));
		assertEquals("/live", ReelApi.sitePath("/live"));
		assertEquals("/clips?id=a_b-c.d&x=%20#top", ReelApi.sitePath("/clips?id=a_b-c.d&x=%20#top"));
	}

	@Test
	public void refused() {
		for (var bad : new String[]{null, "", "live", "@evil.example", "//evil.example", "https://evil", "/\\evil", "/a@b", "/a b", "/a\nb", "/a\tb", "/a:b", "javascript:alert(1)", "/" + "a".repeat(200)})
			assertNull(String.valueOf(bad), ReelApi.sitePath(bad));
		assertEquals("/" + "a".repeat(199), ReelApi.sitePath("/" + "a".repeat(199)));
	}

	@Test
	public void onlyTheSiteHost() {
		assertTrue(ReelApi.onSite(ReelApi.site + "/live"));
		assertFalse(ReelApi.onSite("https://evil.example/live"));
		assertFalse(ReelApi.onSite(ReelApi.site + "@evil.example/x"));
		assertFalse(ReelApi.onSite(null));
	}
}
