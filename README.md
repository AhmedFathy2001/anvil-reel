# Anvil Reel

Replays, clips and live for [Anvil](https://anvilosrs.com), the home for Old School RuneScape players, streamers and clans.

- **OBS clips.** Reel saves an OBS clip of your personal bests, raids, purple chests, pets, new collection log slots, valuable drops, and (if you turn them on) boss kills, deaths and level-ups. A hotkey saves a clip whenever you like.
- **Scene replays.** Reel records your play as a light scene replay, not a video: what is on your screen, tick by tick. Signed out, Reel keeps the replay of each moment you clip on this PC (or everything you play, with **Record replays** on). Nothing goes to Anvil until you sign in and press **Upload**, or export one as a single file and upload it on Anvil's Replays page.
- **Live.** Signed in, you can stream a live view of your game on Anvil. Viewers' messages can show in your chat box, where only you see them.

## Getting started

1. Install Anvil Reel from the Plugin Hub.
2. For clips, open OBS, go to Tools, WebSocket Server Settings, Show Connect Info, and paste the password into Reel's **OBS password** setting. Reel can turn on OBS's Replay Buffer for you, and it never touches your scenes. Clips are saved in Reel's own folder: Source Record is pointed at it, and for the Replay Buffer Reel asks once before changing OBS's recording path.
3. To keep replays and clips on your Anvil profile, share them with your clan, or go live, press **Sign in** in Reel's side panel. Sign-in happens in your browser on anvilosrs.com.

Without an Anvil account you can still keep replays on this PC and post OBS clips to a Discord webhook of your own.

## Privacy: what Reel sends, and when

**Before you sign in, Reel sends nothing to Anvil.** The Sign in button is the opt-in. What Reel kept on this PC while you were signed out goes up only when you press **Upload** after signing in.

Reel only ever contacts:

- **anvilosrs.com**, after you sign in.
- **OBS on this computer** (`ws://localhost:4455` by default), only when you turn on OBS clips and enter the OBS password.
- **A Discord webhook**, only one you paste in yourself (blank by default).
- **RuneLite's party relay**, while you record in a RuneLite party. Reel sends party members one random value so Anvil can show recordings of the same party together. Your party passphrase is never sent anywhere.

After you sign in, Reel sends:

- **Your scene recording**, while recording is on: what is on your screen, including nearby players and NPCs, your own interface, inventory and worn gear, and chat lines as your Anvil chat settings allow. Private messages are off unless you turn them on there. **What you type is never recorded.**
- **Your OBS clips**, and for a clip with no OBS video, one small still of the game view at that moment. The chat box is cut off it and private messages and the world switcher are painted over. No still is taken while your screen is hidden.
- **The names of the RuneLite overlays being drawn** (plugin and overlay names only, never their content), so Anvil can show which plugins it can't draw yet.

What Reel holds back:

- With RuneLite's **World Hider** on, world numbers are removed from everything Reel records or sends, and no still is taken.
- The **Hide screen hotkey** hides your game from recordings and viewers (they see "Be right back") until you press it again. Use it for a bank PIN.
- With **Entity Hider** on, only who it hides is sent, never the friend, clan or party facts behind that.

## Recordings on this PC

While you're signed out, Reel holds the last minute of play in memory only. When a moment you chose to clip happens (a personal best, a raid, a drop worth at least your smallest drop, and boss kills, deaths or level-ups if you turn them on), or you press the clip hotkey, the seconds around it (25 before, 5 after) are saved as a recording on this PC. Turn on **Record replays** to keep everything you play instead. Either way the same privacy applies as for uploads: private messages, what you type, your hidden screen and World Hider.

Recordings are kept in Reel's folder under your RuneLite directory, within the disk space you set. The oldest go first, and any over 14 days old.

When you sign in with recordings saved on this PC, the side panel asks once whether to upload them to Anvil. **Upload** sends them, **Keep on PC** leaves them where they are, and **Delete** removes them (recordings, and OBS clips in Reel's folder). Nothing kept while signed out is uploaded without that press. What was saved while signed in but couldn't go up yet (recorded while Anvil's recording wasn't open, a clip Anvil hadn't answered, your storage full) is retried on its own, but only while you are signed in to the same Anvil account with the same game account logged in. Anything else is asked about, and recordings of another game account are listed only while that account is logged in.

They are listed in the side panel under **Saved on this PC**, each with **Export** and **Delete**. **Export** saves one as a single `.anvilreel` file wherever you choose. Exporting sends nothing anywhere. Upload the file on Anvil's Replays page (anvilosrs.com/replays) when you like. A recording uploaded from a file is marked as such and never counts as proof.

An `.anvilreel` file is a plain ZIP (nothing compressed) of the recording's folder: `who.txt` (the character's name and account hash), the recording's chunks, and the images and settings they use. Any unzip tool opens it.

## License

BSD 2-Clause. See [LICENSE](LICENSE).
