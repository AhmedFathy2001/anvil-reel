package com.anvilreel;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Method;
import net.runelite.client.eventbus.Subscribe;
import org.junit.Test;

/** RuneLite (with assertions on, as in dev clients) refuses to start a plugin whose @Subscribe method isn't named on + the event's simple class name. */
public class SubscriberNamesTest
{
	@Test
	public void everySubscriberIsNamedAfterItsEvent()
	{
		for (Class<?> c : new Class<?>[]{ReelPlugin.class})
		{
			for (Method m : c.getDeclaredMethods())
			{
				if (m.getAnnotation(Subscribe.class) == null) continue;
				assertEquals(c.getSimpleName() + "." + m.getName(), "on" + m.getParameterTypes()[0].getSimpleName(), m.getName());
			}
		}
	}
}
