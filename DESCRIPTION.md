# Butter

**Butter is a performance mod for Minecraft 26.3 on the Vulkan backend.** It makes the game render faster, keeps frame times steadier and lightens the server tick, both in plain vanilla and in large modpacks.

> ⚠️ **Read before installing**
> - Butter is built and tested for **Vulkan**. It may work on OpenGL, but issues there are expected.
> - Butter is **not meant to be used together with Sodium**. They change the same parts of the game.
> - Requires **Fabric API**. **Mod Menu** is optional, for the in-game settings screen.

## What it does

### Rendering
- Uploads chunk meshes to the GPU more efficiently and spreads that work over frames, to avoid stutters.
- Skips drawing what you can't see: hidden chunk sections, distant block entities, and mobs, chests and signs behind walls.
- Keeps the chunks it has built, in memory and on disk, and reuses them when you come back instead of building them again.
- Lighter particles: they are drawn in batches, and big groups of them behind walls are skipped.
- Lighter leaf rendering, with a choice between Detailed, Smart and Fast.

### Frame pacing
- Spreads heavy work over frames: chunk rebuilds, light updates and block entity updates, so one busy frame doesn't freeze the game.
- Never delays chunk updates right around you, so blocks you or other players change nearby update instantly.
- **Low Latency Mode** (off by default): when the graphics card limits your FPS, each frame starts just in time for it, so the mouse feels quicker.

### Server and world (singleplayer)
- Faster villager and point-of-interest lookups, including on worlds taller than vanilla.
- Faster entity selectors (`@e[tag=...]`, `@e[type=...]`) for datapacks and commands that run them many times per tick.
- Less memory garbage when chunks are saved and loaded.
- Releases the old world from memory when you leave it.

### Modpack helpers
- Generic fixes for problems that show up in big modpacks: faster atlas building when mods create textures while playing, less log spam, and skipping work another mod already does.
- Butter detects some well-known performance mods and turns off its own version of a feature when another mod already covers it.

### Quality of life
- **Smooth zoom** (default key: C). Your hand hides while zooming, like with the spyglass.
- **FPS HUD** with simple and detailed modes and a choice of corner.
- **Profiles** (for example Balanced) that set many options at once.
- **Automatic undo:** after you change Butter's settings, it can restore the previous ones if the game clearly got slower. It compares different moments of play, so read its tooltip before relying on it.

## Settings

Open the settings from Mod Menu or from the Video Settings screen. The **General**, **Video** and **Quality** tabs hold what most players need. Everything technical sits in the **Advanced** tab, grouped by area, and every option has its own description.

The **Diagnostics** switch under Advanced is off by default. Turn it on only if you want to report a performance problem: it records where frame and tick time goes and writes reports to the log when you leave a world.

## How it was made

Butter was developed **with the help of AI** (Anthropic's Claude) and **tested build by build** in real play. Every version was tested in plain vanilla and in a 600+ mod pack, with in-game profiling and before/after measurements guiding each change. Changes that didn't hold up in testing were removed.

AI-assisted code can still have bugs. If something breaks, please report it.

## Reporting problems

Please include:
- your `latest.log`;
- your mod list;
- whether you are on Vulkan or OpenGL.

For performance problems, turn on **Diagnostics**, play until the problem happens, leave the world, and send the log.

Contact on Discord: **gasusu**

## License

MIT
