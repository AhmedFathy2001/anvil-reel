package com.anvilreel;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Which right-click sub-menu shows: the one whose row the mouse is on, kept while the mouse is off the rows. */
public class SubMenuTest {
	// A menu at (100, 50), 120 wide, three rows (15 each) under the title: rows start at 50 + 67 - 3 - 45 = 69.
	static final int[][] BOX = {null, {220, 84, 90, 52}, null};

	static int at(int was, int mx, int my) { return SceneTape.subOpen(was, mx, my, 100, 50, 120, 67, BOX); }

	@Test
	public void opensOverItsRow() {
		assertEquals(1, at(-1, 150, 90));
		assertEquals(-1, at(-1, 150, 72));
	}

	@Test
	public void keptInTheSubMenuOrOnTheTitle() {
		assertEquals(1, at(1, 250, 100));
		assertEquals(1, at(1, 150, 55));
	}

	@Test
	public void anotherRowClosesIt() {
		assertEquals(-1, at(1, 150, 110));
		assertEquals(-1, at(1, 150, 70));
	}

	@Test
	public void noneWithoutOne() {
		assertEquals(-1, at(-1, 250, 100));
		assertEquals(-1, at(0, 250, 100));
	}
}
