package com.anvilreel;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static com.anvilreel.DeviceSignIn.isSiteUrl;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The sign-in browser pin: only the CONFIGURED home origin + /link-device may ever open (§8 shape,
 * anchored to the member-typed Site URL instead of a hardcoded host). */
public class DeviceSignInTest
{
	private static final String HOME = "https://clan.anvilosrs.com";

	@Test
	public void acceptsOwnLinkDevicePage()
	{
		assertTrue(isSiteUrl(HOME, HOME + "/link-device"));
		assertTrue(isSiteUrl(HOME, HOME + "/link-device?code=ABCD-EFGH"));
	}

	@Test
	public void refusesForeignHosts()
	{
		assertFalse(isSiteUrl(HOME, "https://evil.com/link-device"));
		assertFalse(isSiteUrl(HOME, "https://clan.anvilosrs.com.evil.com/link-device"));
	}

	@Test
	public void refusesLookalikeAuthorityTricks()
	{
		assertFalse(isSiteUrl(HOME, "https://clan.anvilosrs.com@evil.com/link-device"));
		assertFalse(isSiteUrl(HOME, "https://clan.anvilosrs.com:8443/link-device")); // port mismatch
	}

	@Test
	public void refusesOtherPathsOnOwnHost()
	{
		assertFalse(isSiteUrl(HOME, HOME + "/"));
		assertFalse(isSiteUrl(HOME, HOME + "/profile"));
	}

	@Test
	public void refusesSchemeDowngrade()
	{
		// A https home never opens a http page; a deliberate http dev home may open its own http page.
		assertFalse(isSiteUrl(HOME, "http://clan.anvilosrs.com/link-device"));
		assertTrue(isSiteUrl("http://localhost:3000", "http://localhost:3000/link-device"));
	}

	@Test
	public void refusesGarbage()
	{
		assertFalse(isSiteUrl(HOME, null));
		assertFalse(isSiteUrl(HOME, ""));
		assertFalse(isSiteUrl(HOME, "javascript:alert(1)"));
		assertFalse(isSiteUrl(null, HOME + "/link-device"));
	}

	@Test
	public void cancelledFlowRunsNoFurtherSteps()
	{
		// The flow polls on RuneLite's shared executor, which outlives the plugin; a cancel at
		// shutdown must leave every queued step a no-op (no request, no callback).
		List<Runnable> queued = new ArrayList<>();
		List<Object> callbacks = new ArrayList<>();
		DeviceSignIn flow = new DeviceSignIn(() -> { throw new AssertionError("no request after cancel"); }, c -> { throw new AssertionError("no poll after cancel"); }, url -> { }, (step, delayMs) -> queued.add(step));
		flow.run(callbacks::add, callbacks::add);
		flow.cancel();
		for (Runnable step : new ArrayList<>(queued))
		{
			step.run();
		}
		assertEquals(1, queued.size());
		assertTrue(callbacks.isEmpty());
	}
}
