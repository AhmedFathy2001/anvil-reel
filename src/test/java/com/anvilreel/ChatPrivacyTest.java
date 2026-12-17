package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.util.*;
import java.util.function.Supplier;
import net.runelite.api.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

/** Nothing typed reaches a tape: a private message being written (its prompt, the name, the text) and the input line. */
public class ChatPrivacyTest {
	static Widget w(int id, int type, String text, Widget... kids) {
		var m = new HashMap<String, Object>();
		m.put("getId", id);
		m.put("getType", type);
		m.put("getCanvasLocation", (Supplier<Object>) () -> new Point(10, 400));
		m.put("getWidth", type == 0 ? 500 : 300);
		m.put("getHeight", type == 0 ? 140 : 20);
		m.put("getText", text);
		m.put("getSpriteId", -1);
		m.put("getItemId", -1);
		m.put("getIndex", -1);
		m.put("getFontId", 495);
		if (kids.length > 0) m.put("getStaticChildren", kids);
		return TapeRig.fake(Widget.class, m);
	}

	@Test public void aPrivateMessageBeingTypedNeverReachesTheTape() {
		var chatbox = w(InterfaceID.Chatbox.UNIVERSE, 0, "",
			w(InterfaceID.Chatbox.CHAT_ALL_TEXT1, 4, "All"),
			w(InterfaceID.Chatbox.INPUT, 4, "Bob: what I am typing in public*"),
			w(InterfaceID.Chatbox.MES_LAYER, 0, "",
				w(InterfaceID.Chatbox.MES_TEXT, 4, "Enter message to send to Alice Secret:"),
				w(InterfaceID.Chatbox.MES_TEXT2, 4, "meet me at w330*"),
				w(InterfaceID.Chatbox.MES_LAYER_SCROLLCONTENTS, 0, "", w(InterfaceID.Chatbox.MES_LAYER_SCROLLCONTENTS + 1, 4, "Carol Recent"))));
		Map<String, Object> c = new HashMap<>();
		c.put("getWidgetRoots", (Supplier<Object>) () -> new Widget[]{chatbox});
		var client = TapeRig.fake(Client.class, c);
		var u = SceneTape.ui(client, Map.of());
		var json = new Gson().toJson(u);
		// The rest of the chatbox still draws.
		assertTrue(json, json.contains("\"All\""));
		for (var leak : List.of("typing in public", "Enter message", "Alice", "w330", "Carol")) assertFalse(leak + " in " + json, json.contains(leak));
	}
}
