# GLBBox Guide (commands and settings reference)

[README](../README.en.md) · [日本語](GUIDE.md) · [How it works (Japanese)](HOW_IT_WORKS.md) · [Resource pack manual](RESOURCEPACK.en.md)

A reference of the commands, settings, recommended values and how to look things up by symptom. The overview of the whole system is in the [README](../README.en.md).

## Contents

- [Commands](#commands)
- [Performance tuning (`/glbbox opt`)](#performance-tuning-glbbox-opt)
  - [Recommended settings](#recommended-settings) · [What the author's machine can run](#what-the-authors-machine-can-run-a-guide) · [Narrowing down a problem](#when-something-odd-happens-narrowing-it-down)
  - [About dynamic](#about-dynamic-lower-the-quality-only-when-seen-from-afar) · [About parallax](#about-parallax-correcting-tracking-wobble) · [Pick by symptom](#pick-by-symptom)
- [Configuration](#configuration)
- [Check orientation once](#check-orientation-once)
- [Performance and quality](#performance-and-quality)
- [All upscale modes](#all-upscale-modes)
- [Troubleshooting](#troubleshooting)

## Commands

Permission `glbbox.admin` (default: OP). Aliases: `/gbox`, `/glb`.

| Command | Description |
|---|---|
| `/glbbox create <name> [block\|air] [size:WxHxD\|size:N] [x4\|x9\|x16\|x25] [x y z [world]]` | Create a box (default: where you look; no size limit). `air` creates a hollow "hologram"; `x4`–`x36` are [upscale](../README.en.md#upscale-needs-the-resource-pack) |
| `/glbbox density <name> [x4\|x9\|x16\|x25]` | Show / change the quality level (x36 and above need the unlock) |
| `/glbbox unlock [off]` | **Unlocks the x36-and-above modes** (`off` locks them again). While locked they are not offered in tab completion and typing one is an error |
| `/glbbox profile [seconds\|stop]` | **Measures what is the bottleneck** (default 15 s, 3–300 s). Move around the box while it runs. Can be run from the server console; the report goes to the server log (`latest.log`) as `[profile]` lines, with a guess at which part is the limit (render, connection, client or the server's main thread). The client's own FPS cannot be measured from the server. No cost while not measuring |
| `/glbbox opt [status\|reset\|hide\|tight\|margin\|idle\|minpx\|preshow\|toggles\|tiles\|minchange\|adapt\|gpuduty\|lod\|lodstep\|parallax\|edge\|edgemin\|edgefade\|edgemotion\|conenarrow\|cone\|conenear\|conedist\|coneblank\|bundle\|inflight\|lag\|hidemode ...]` | Switch the optimisations for heavy upscaled boxes one at a time ([Performance tuning](#performance-tuning-glbbox-opt)); without arguments it lists the current settings |
| `/glbbox render [cpu\|gpu\|status\|budget <n/s\|off>]` | Switch the renderer, show its state. `budget` caps the map updates sent to one player (the same setting as `opt tiles`) |
| `/glbbox resize <name> <w> <h> <d>` | Resize later (keeps horizontal centre and floor height, reuses maps, refits the model) |
| `/glbbox ground <name> [offset]` | Put the feet on the floor; positive lifts, negative sinks |
| `/glbbox remove <name>` | Remove box and frames |
| `/glbbox model <name> <file\|none>` / `models` | Assign / unassign a GLB; list GLBs |
| `/glbbox anim <name> list \| set <name\|n\|none> \| play \| pause \| stop \| speed <x> \| loop <true\|false> \| time <s>` | Animation control |
| `/glbbox fit <name> <anim\|static\|none> [size\|auto]` | Model size (longest side in blocks); `auto` fits one pose to 95% of the box |
| `/glbbox transform <name> scale <x> \| offset <x y z> \| rotate <yaw pitch roll> \| align <center\|ground> \| reset` | Fine placement |
| `/glbbox quality <name> ss <1-4> \| dither <0-2> \| fps <1-240> \| background <#RRGGBB\|none> \| mindist <blocks\|off> \| reset` | Per-box quality |
| `/glbbox ctltest [x y z [world]]` / `ctltest clear` | Upscale check: four frames in one block should read 2×2 |
| `/glbbox frametest [x y z [world]]` / `frametest clear` | Diagnostic: spawns a grid of glow item frames in front of stone to see whether they can be moved to / spawned at fractional positions (with and without `fixed`), and logs where each ends up right after and two seconds later. `clear` removes them |
| `/glbbox info <name>` / `list` / `tp <name>` / `refresh <name>` / `reload` | Info, list, teleport, respawn frames, reload config and models |
| `/glbbox stats <name>` | Diagnostics: update interval, job time, eye-estimate error, packets sent |
| `/glbbox predict [ticks]` / `predict tap <ticks>` | Temporarily adjust eye prediction |
| `/glbbox debug <name> [on\|off]` | Orientation test pattern |
| `/glbbox snapshot <name> [x y z]` | Write the faces visible from a position to PNG |

## Performance tuning (`/glbbox opt`)

Upscaled boxes (x16 and above in particular) are heavy on both server and client. `/glbbox opt` switches the optimisations **at runtime, one at a time**, so you can compare their effect. Values are saved to `config.yml`. Defaults are all OFF (or modest).

| Command | `config.yml` key | Default | Meaning |
|---|---|---|---|
| `/glbbox opt` | — | — | Show the current settings |
| `/glbbox opt reset` | — | — | Back to the defaults (the CPU/GPU choice is not reset) |
| `/glbbox render cpu\|gpu` | `render.backend` | cpu | Render tiles on the CPU or the GPU (OpenCL) |
| `/glbbox opt hide on\|off` | `render.hide-empty-frames` | off | **Hide** the frames of tiles with no picture from the viewer; the client draws fewer frames, FPS rises |
| `/glbbox opt inflight <KB\|off>` | `render.max-inflight-kb` | 4096 | **Prevents kicks from sending too much.** While more than this much map data is queued for a connection and not yet flushed to its socket, no new render job starts for that player. When maps come faster than the connection can encode (compress) them, as with the GPU backend at x36, the queue grows without limit, the keep-alive ends up behind it and the player is kicked |
| `/glbbox opt lag <ms\|off>` | `render.client-lag-limit` | off | **Holds updates back while the client is behind.** Pings (answered by the client's main thread) measure how far behind it is with applying updates; above the limit (try 80 ms) no new render job starts for that player. Prevents "late, then suddenly very fast". Useful with the GPU backend at x36 |
| `/glbbox opt bundle on\|off` | `render.bundle-updates` | off | **Sends all the maps of one render job as one bundle packet.** The client applies them together once all have arrived, so no frame shows some tiles updated and others not (tiles late / missing for a moment). Matters most when hundreds of maps go out per job (x36) |
| `/glbbox opt parallax on\|off\|<0-3>` | `render.parallax` | off | **Keeps maps on the real camera between updates, on the client.** Each map's header says which eye its picture was drawn for; the shader slides the map along its face by the camera's movement since then. This is meant to cancel tracking wobble (late updates, a slightly wrong server estimate). The value scales the assumed depth of the model behind the face (1 = half the box size). **Needs the updated resource pack.** On the author's machine (RTX 3070, local server) it reduced tracking wobble when the load was light, with almost no change in load (an impression, not a measurement). On x36 3×3×3 the model sometimes breaks apart for a fraction of a second; the cause has not been confirmed. Try values near 1 (e.g. 0.8) |
| `/glbbox opt edge on\|off` / `edgemin <0-1>` / `edgefade <blocks>` | `render.parallax-edge` / `-edge-min` / `-edge-fade` | on / 0 / 0.5 | **Keeps parallax from opening gaps at corners and edges.** Weakens the sliding along an axis the eye is outside the box on (the neighbouring face is visible there). `edge` switches this on or off; `edgemin` is the share kept once weakened (0 = none, 1 = no weakening); `edgefade` is how many blocks outside the box it takes to get there. The more it is weakened, the fewer gaps, and the weaker the sideways correction seen from a corner |
| `/glbbox create <name> [block\|air] dynamic <quality> <quality> [size:N]` / `/glbbox dynamic <name> [<far quality>\|off]` | per-box `dynamic-min` | off | **A box whose quality rises as you get close and drops as you move away** (**dynamic**). Example: `/glbbox create aa barrier dynamic x9 x36 size:2` is x36 up close and x9 from afar, switched per player by the distance to the box surface. **The switching distance** is set with `dist:5` (at creation) or `/glbbox dynamic <name> dist 5` (the far quality from 5 blocks off the surface; `dist auto` goes back to deriving it from `opt lodstep`). The two qualities can be any pair where the far one is coarser (non-dividing pairs such as x9 with x25 use a new method that is not yet checked in game). Frames are built for the near (x36) quality; far away the unused frames are hidden from that player. Only works while `hide` is ON. Set it on an existing box with `dynamic <name> x9`, remove with `off` |
| `/glbbox opt edgemotion <0-1\|off>` | `render.parallax-edge-motion` | 0 (off) | **Applies the corner weakening only while the camera moves toward or away from the corner.** It measures the share of the camera's velocity that points toward or away from the corner (the seam line between two faces) in the plane perpendicular to it: at or above this value the weakening is full, 0.2 below it there is none, and in between it is smooth. Moving round a corner or along a seam keeps the correction, so there is less wobble. Slow movement (under 0.25 blocks/s) has no usable direction and is always weakened. 0 / `off` always weakens, as before. Only works while `edge` is on |
| `/glbbox opt lod on\|off` / `lodstep <blocks>` | `render.lod` / `render.lod-step` | off / 1.5 | **Coarser maps when far away** (LOD — an optional extra for squeezing out more FPS; it does not make close-up viewing lighter. At the default distances the map keeps about 9× the detail the screen can show, so the look is preserved). Depending on the distance from the box surface (in steps of `lod-step`, default 1.5 blocks) 2×2, 3×3, 6×6 … cells share one map: 4–36× fewer frames and updates. **Needs the updated resource pack.** Works only with `hide` ON |
| `/glbbox opt lodspread <maps\|off>` | `render.lod-switch-spread-maps` | 96 | **Spreads a dynamic box's quality switch (coming closer and going away) over several updates.** When the pictures of hundreds to a thousand visible maps (about 10–16 MB) reach the client in one frame, it hitches for a moment. So each update switches only this many maps' worth of the view (one block of a face at a time, the middle of the view first); the rest keep their coarser picture, still updated. `off` switches everything at once (the old behaviour). Smaller means less hitching but the edge of the view gets its finer picture later |
| `/glbbox opt focus on\|off` / `focus max <maps per block>` / `focus reach <cells>` | `render.focus` / `-focus-max-density` / `-focus-reach` | off / 12 / 2 | **Experimental. When you come close and the model has shrunk to a few blocks of a face, makes just that part finer.** The idle frames of the face carry a finer grid (four more header pixels put a map in another cell), so close up it stays sharp for about the same number of maps. Works on **upscaled boxes that are not dynamic** only. Needs the updated resource pack. `max` is the finest grid (2-31), `reach` how far a frame may hang from the cell it draws (0-7); larger is finer, but a picture can vanish when its frame leaves the screen. How it works: HOW_IT_WORKS 14.10 |
| `/glbbox opt focus detail <factor\|off>` | `render.focus-detail` | 1.3 | How fine focus goes, relative to what the screen can show at the viewer's distance from the face (1080p, 70 degrees: about 6 / distance maps per block). Finer cannot be seen, only sent, so the grid gets coarser the farther you are and falls back to the box's own grid when you leave. 1.5-2 = crisper; 0 / off = always as fine as the frames allow |
| `render.focus-ref-distance` | 1.5 | The distance (blocks) at which the box's own grid (x4, …) looks the way you set it. Closer than that focus only keeps that look, never finer. 0 = off. `/glbbox opt focus refdist <blocks\|off>` |
| `/glbbox opt hidemode item\|entity` | `render.hide-mode` | entity | **How** frames are hidden. `entity` removes the frame from that client (every re-show is a spawn). `item` sends that viewer an **empty item** instead: the entity stays, re-showing is one tiny packet and no spawn, and it is done straight from the render thread the moment a picture appears |
| `/glbbox opt tight on\|off` | `render.hide-tight` | on | **Hides the frames of empty maps on faces the viewer is in front of** (TIGHT-HIDE). Before, `preshow` kept every frame of a face within its distance of the plane even without a picture, and that test also applied on the near side of the face, so **the closer you got to the front of a face, the more empty frames stayed.** On, nothing is forced in front of the face; `preshow` only covers the side you are about to come round from and the moment you are about to cross the plane. Only works while `hide` is on. Off = the old behaviour |
| `/glbbox opt idle <ticks>` | `render.hide-empty-idle-ticks` | 20 | **Wait** (ticks) between a map becoming empty and its frame being hidden. 0 hides it at once (it comes back the moment a picture returns) |
| `/glbbox opt minpx <n>` | `render.hide-empty-min-pixels` | 1 | **A map with fewer opaque pixels than this counts as empty.** 1 = only a map with nothing at all in it. Larger values also hide the frame of a map with a few stray pixels at its edge, and those pixels disappear |
| `/glbbox opt margin <0-8>` | `render.hide-empty-margin` | 3 | How many tiles **around a picture tile keep their frame**. Small = fewer frames, but model edges (hair tips…) can flicker missing |
| `/glbbox opt preshow <blocks\|off>` | `render.hide-preshow-distance` | 0.75 | **Show a face's frames in advance** when the viewer is this close to its plane (or about to cross it within ~0.35 s). Shortens the delay when walking round to another face. Large values show many more frames. With `tight` on it does not apply in front of the face, only to the side you come round from |
| `/glbbox opt toggles <n>` | `render.frame-toggles-per-tick` | 300 | Max frames **shown per tick and viewer** (hiding: half). Small = fewer server hitches, slower to complete |
| `/glbbox opt tiles <n/s\|off>` | `render.client-tile-budget` | off | Cap on **map updates per second** sent to the client. Above what it can handle, updates pile up and play back late and too fast. About 2,500–3,000 here |
| `/glbbox opt minchange <pixels>` | `render.min-changed-pixels` | 0 | A tile that changed in **fewer pixels than this is not sent yet** (kept for later; the periodic full refresh catches up). Fewer updates. Try 20–100 |
| `/glbbox opt adapt on\|off` | `render.adaptive-rate` | off | **Slow updates down automatically** when the client lags (its end-of-tick packets get late). An alternative to a fixed `tiles` cap |
| `/glbbox opt gpuduty <0-1\|off>` | `render.gpu-duty` | off | With the GPU backend, the **share of time our rendering may use the GPU**. For when the game and the renderer fight over it. 0.25 waits 4× the job time between jobs |
| `/glbbox opt conenarrow on\|off` | `render.view-cone-narrow` | off | Master switch of the **narrow view cone close to a box** (CONE-NARROW). It is detached: while off nothing changes. On, the `cone` settings below apply, and updates for maps off screen stop when you are close. The client's FOV is unknown, so **a cone that is too narrow leaves the screen edge blank** (on ultrawide or wide-FOV screens use 75–85 for `conenear`) |
| `/glbbox opt cone <30-180>` | `render.view-cone-degrees` | 105 | **Half angle** (degrees) of the view cone; tiles outside it are not drawn (when far away) |
| `/glbbox opt conenear <degrees\|off>` | `render.view-cone-near-degrees` | 70 | **Half angle close to a box** (only while `conenarrow` is on). `off` = do not narrow |
| `/glbbox opt conedist <blocks>` | `render.view-cone-near-distance` | 1.5 | Within how many blocks of the box the close value is used (it is back to the wide one at twice that). A fast turn of the view widens it for a moment |
| `/glbbox opt coneblank <n\|off>` | `render.view-cone-blank-jobs` | 8 | A tile that stays outside the cone for this many render jobs is **blanked, so its frame can be hidden** (only while `conenarrow` is on). It shows a moment late when you turn back |

Per-box quality is set with `/glbbox quality <box> ss <1-4> \| fps <1-240>` (on the GPU, `ss 1` cuts the GPU load to about a quarter).

### Recommended settings

First, **change nothing and use x4–x16.** Then adjust to your setup:

| Setting | Recommendation |
|---|---|
| **Mode (x4–x441)** | **x4–x16 are recommended.** x25 can be selected. **x36 and above are locked and need `/glbbox unlock`.** **x36 was the lowest line at which the author's PC (Ryzen 5 3600 / RTX 3070) kept a 3×3×3 box working at an acceptable level** (the client runs at about 60 FPS and the maps update a little slower than that, with some delay). With `dynamic x9 x36`, going to x36 only when you come close, it is fine (see "About dynamic" below). A weaker PC should be heavier, but that has not been checked. x36 and above need tuning with `opt` (`tiles`, `lag`, `dynamic` and so on), and x49 and above have not been run in the game. Costs such as rebuilding map textures on the client grow with the number of maps, so lower the mode for big boxes. |
| **fps** (`/glbbox quality <box> fps`, or `render.fps`) | Default 30. Raise it (up to 240) for smoother animation and camera tracking; it costs more rendering and sending. Set it to what your machine can take. |
| **backend** (`/glbbox render gpu`) | **With a reasonably capable discrete graphics card, use `gpu`.** Rendering gets much faster. It can, however, send more updates than the client can apply (x25 and above); hold it back with `opt tiles` or `opt lag`. On integrated or old graphics cards, the CPU backend can be steadier. |
| **hide** (`/glbbox opt hide on`) | **Recommended if the (client) CPU is weak.** It only hides frames nobody can see, so **the picture hardly changes** while fewer frames are drawn. |
| **tight** (`/glbbox opt tight on`, `margin` / `idle` / `minpx`) | **If you use `hide`, leave this on (the default).** It hides **the frames of empty maps even when you are right in front of a face**, so far fewer frames are drawn close up. On the author's machine this made the client much lighter (not measured with numbers). To cut more, try in this order: 1) `opt margin 1` (less padding around maps with a picture; 0–8 tiles), 2) `opt idle 5` (shorter wait before hiding; 0 = at once), 3) `opt minpx 20` (maps with only a few stray pixels count as empty — **those pixels disappear**). **Frames can take a little longer to appear when you walk round to another face**; widen `opt preshow` if so. `opt tight off` goes back to the old behaviour. |
| **parallax** (`/glbbox opt parallax on`) | **Try it if tracking wobble bothers you.** Between two updates, the client's shader keeps sliding the maps onto the real camera. **It hardly changes the load** (the data sent stays the size of the picture update). It **needs the updated resource pack** (reload with F3 + T). 1 is the default; adjust between 0.5 and 2 (the author uses 0.8). Its limits are in "About parallax" below. If a symptom appears, switch it off and compare. |
| **dynamic** (`create ... dynamic x9 x36`) | **Try it if a plain x36 box is heavy when you stand back and see all of it, and gets lighter when you come close.** It lowers the quality only when seen from afar (e.g. x9) and goes back to the full quality (x36) when you approach; the close-up picture does not change. How to use it: see "About dynamic" below. |
| **edge** (`opt edgemin 0.2` / `opt edgefade 1.5`) | **If you use parallax, the author recommends `edgemin 0.2` and `edgefade 1.5`.** It keeps gaps from opening at the seams when you come close from a corner. The defaults are `edgemin 0` and `edgefade 0.5` (gaps are least likely, but **at a corner the sideways correction is cut off, so the wobble can increase a little and may bother you**). The recommended values keep 20% of the correction and fade it out slowly over 1.5 blocks. More in "About parallax" below. |
| **edgemotion** (`/glbbox opt edgemotion 0.6`) | **Try it if the wobble from `edge` bothers you (with `parallax` and `edge` on).** The `edge` weakening also cuts the sideways correction at a corner, so **there is more wobble when you move round a corner.** `edgemotion` applies the weakening **only while the camera moves toward or away from the corner**; moving round it or along a seam keeps the correction, so there is less wobble. **Start around 0.6** (0–1; the larger, the more it is limited to movement straight at the corner). The default is 0 (off): always weakened, as before. **Not yet checked in game.** Slow movement (under 0.25 blocks/s) has no usable direction and is always weakened. |
| **bundle** (`/glbbox opt bundle on`) | **It hardly changes the load.** Use it **only if synchronisation glitches bother you**, e.g. some tiles late or missing for a moment. What it does in extreme setups (x36 on the GPU, poor connections) has not been verified. If nothing bothers you, leave it off. |

**An honest note.**
- The mechanisms for lightening and tuning have piled up, and **the structure has become quite complex.**
- **The cause of the instability at x25 and x36 is unknown.** It has not been separated into a real lack of hardware versus delays, glitches and interactions between settings that come with more maps and more complexity. It has not been checked whether a stronger machine shows the same symptoms.
- The author has one machine (RTX 3070, local server). For some settings it is **not clear whether the effect is real or just noise.** In particular `bundle`, `lag`, `inflight`, `tiles`, `adapt` and `minchange` cannot be called proven. `parallax` is the author's visual impression too, not something measured.
- "Helps" in this manual means "should help by how it works". **Check on your own machine: switch them one at a time and compare `/glbbox stats` and FPS.** The reliable way is `opt reset`, then turn them on one by one.

### What the author's machine can run (a guide)

Results on the author's machine (**Ryzen 5 3600 / RTX 3070 / 32 GB RAM (DDR4-2400)**, GPU backend, local server). **This machine is the lowest spec at which x36 still worked at an acceptable level.**

- **A 3×3×3 box at x36 worked at an acceptable level: the client ran at about 60 FPS and the maps updated a little slower than that, with some delay.** That is this PC's lowest line. Combined with `dynamic` (coarser maps when far away) it is fine.
- **For a 4×4×4 box, x16 is that lowest line.** A 4×4×4 box at x16 (effectively) with `dynamic x9` **held 100 FPS or more.**
- **On this PC, going finer than that (a bigger box or a higher mode) makes rendering lag, and the maps' own FPS drops and arrives late.** The picture then looks as if it wobbles relative to the view, and becomes unstable. How far a weaker PC gets has not been checked.

One spark profile of the client showed about half of the render thread going to **work that grows with the number of visible maps** (searching the list of draw types, and rebuilding the maps that were updated). The author thinks this is why how much runs is set by the number of maps. It is one profile on one PC, so this is not certain.

The settings at the time (the values `/glbbox opt` shows; items that were not saved are at their defaults):

```
backend=gpu fps=60 hide=on tight=on margin=3 idle=20 minpx=1 preshow=0.75 hidemode=entity lod=off parallax=1 edge=on edgemin=0.5 edgefade=1.5 edgemotion=0 conenarrow=on conenear=70 conedist=1.5 coneblank=8 bundle=on adapt=on lag=150 tiles=2500 inflight=4096 minchange=0 gpuduty=0 toggles=300 unlock=on
```

### When something odd happens (narrowing it down)

**If something odd happens and you do not know why (a picture missing or shifted, frames vanishing, heaviness…), we recommend switching the lightening settings off one at a time to narrow it down.** That is why **every one of them can be switched on and off by command** (no restart needed).

1. Check the current settings with `/glbbox opt`.
2. Switch off **one** suspect and see whether the symptom goes. If it does, that is the cause. If not, put it back and switch off the next:
   - `opt hide off` / `opt tight off` / `opt lod off` / `opt parallax off` / `opt edge off` / `opt edgemotion off` / `opt conenarrow off`
   - `opt bundle off` / `opt adapt off` / `opt lag off` / `opt inflight off` / `opt tiles off` / `opt minchange 0` / `opt gpuduty off` / `opt preshow off` / `opt hidemode entity`
   - per box, `dynamic`: `/glbbox dynamic <name> off`
3. To go back to the baseline in one go, use `opt reset` (the CPU/GPU choice is not reset). Then turn them on one by one to find which one brings the symptom.

Once you know the cause, leave that setting off, or ease the ones that take a value (`opt margin` / `opt idle` / `opt minpx`). A report with the steps to reproduce helps a lot.

### About dynamic (lower the quality only when seen from afar)

**A dynamic box gets sharper as you come close and coarser as you move away.** An ordinary box sends the same quality and the same number of maps from anywhere. A box at x36 can be **heavy when you stand back and all of it is in view, and lighter when you come close** (less of it is in view). In that case the fine detail is hardly visible in screen pixels from afar anyway, so dynamic lowers the quality only when seen from afar.

```
/glbbox create aa barrier dynamic x9 x36 size:2
```

- x36 up close, x9 from afar, switched automatically per player from that player's position. The order in which you write the two qualities does not matter.
- **An example for using x36**: `create aa barrier dynamic x9 x36 dist:1 size:3`. **x36 only when you come within 1 block of the surface and the picture quality starts to matter**, x9 farther away. On the author's machine x36 runs reasonably this way, and **the lag when it switches was not much of a bother** (the author's impression, not measured).
- **The hitch at the switch**: when the quality goes from coarse to fine, the pictures of hundreds of visible maps would be re-sent at once and the frames hitch for a moment. To avoid that, the switch (both ways, and the MixedLod pairs too) is **spread over several updates** (one block of a face at a time, the middle of the view first, 96 maps' worth per update; `opt lodspread`). While it runs, the part that has not switched yet keeps being updated at its old quality.
- **Switching distance**: add `dist:5` (`... dynamic x9 x36 dist:5 size:2`) to get the far quality from 5 blocks off the box surface. Change it later with `/glbbox dynamic aa dist 5`; `dist auto` goes back to deriving it from `opt lodstep`.
- For an existing box, `/glbbox dynamic aa x9` sets the far quality (the near quality is the box's current one). `/glbbox dynamic aa off` removes it; `/glbbox dynamic aa` shows the current setting.
- **Any combination works as long as the far quality is coarser than the near one** (x9 with x36, x9 with x25, x16 with x121 ...). Pairs whose maps per block divide evenly (x9 with x36 ...) use the classic grouping; pairs that do not (x9 with x25 ...) use a **borrowed-frame method** (`MixedLod`): each far map is hosted by a near-quality frame in the same block cell. The latter is new and not yet checked in game.
- Frames are built for the near quality (x36); far away the unused ones are hidden from that player. **It only works while `render.hide-empty-frames` (`opt hide on`) is ON.**
- The switch is ordered so the picture does not break (when coming closer, the frames are shown first and everything is switched together). How: `docs/HOW_IT_WORKS.md`, section 14.8.
- **Not confirmed**: the author has not verified enough in game how the switch looks or how much load it saves. The client may stutter for a moment when it switches.

### About parallax (correcting tracking wobble)

**A slow sway while walking comes from View Bobbing** (the up-and-down swing of the screen as you walk). View Bobbing only moves the camera inside the drawing transform, so the shader cannot read it as part of the camera position and parallax cannot correct it: the picture sways against the world with every step. **Turn View Bobbing OFF in the game settings (Options → Controls) and it goes away.** Confirmed on the author's machine. A correction was tried, but it gave errors, so it is not included.

The picture is the model seen through a window **from the eye at the moment it was drawn**. When the eye moves, the picture stands still until the next update arrives. Together with a slightly wrong server estimate and network delay, this makes tracking wobble when you move close.

With `opt parallax on` every map carries in its header which eye its picture was drawn for. Each frame the shader slides the map along its face by the camera's movement since then. **When the camera has moved towards or away from the face it also scales the picture about the camera** (the model should look bigger as you come closer), so the picture keeps following the camera even when updates are late.

- **Off by default.** Use `/glbbox opt parallax on` (or `<0-3>` to give the factor) and **update the resource pack**.
- The factor is an assumption about how far behind the face the model sits. 1 is half the box size. Larger if the model is deeper, smaller if it is near the face.
- It works on upscaled boxes (x4 and above) only, not on ordinary x1 boxes.
- **Corners and edges**: sliding a plate opens a gap, or an overlap, at the edge it shares with the neighbouring face in that direction, and the closer you get the bigger it is. So the sliding along an axis along which the eye is outside the box (the neighbouring face is visible there) is weakened; by default it is switched off 0.5 blocks outside. **Looking at a corner so that two faces are visible, the sideways correction does not work.** You can tune it: `opt edge off` turns the weakening off (gaps can open, the correction stays whole), `opt edgemin <0-1>` is the share kept once weakened (default 0), `opt edgefade <blocks>` is the distance it fades over (default 0.5; larger fades more slowly). **With the defaults (`edgemin 0`, `edgefade 0.5`) the sideways correction is cut off early at a corner, so the wobble can increase a little and may bother you.** If it does, try the recommendation. **Also, `opt edgemotion <0-1>` limits the weakening to when the camera moves toward or away from the corner** (default 0 = always, whatever the movement). When the share of the camera velocity that is radial (toward or away from the corner, perpendicular to the seam line) reaches this value, the weakening is fully on; moving around the corner or along the seam keeps the full correction (try about 0.6). At slow speeds (under 0.25 blocks/s) the direction is meaningless, so it is always applied. **The author recommends `opt edgemin 0.2` and `opt edgefade 1.5`:** at a corner it keeps 20% of the sideways correction and fades it out gently over 1.5 blocks.
- **Limits**: it assumes one depth and moves each plate by a slide plus a scaling about the camera. It cannot fix the different parallax of near and far parts. Because each plate moves, a gap or overlap of a few centimetres can show at map borders. When the client stalls for long and the camera has moved 0.3–0.45 blocks or more from the drawn eye, the correction fades to 0 (to keep the direction from flipping and breaking the model apart).
- **Not confirmed**: on x36 3×3×3 the model sometimes broke apart. The cause, as the author observed, was a gap opening at the edge between faces when coming close from a corner. The measure above was added; whether it fixed it has not been checked.
- How it works: `docs/HOW_IT_WORKS.md`, section 14.9.

### Pick by symptom

| Symptom | Try first |
|---|---|
| Low FPS | `opt hide on`, then `opt margin 2`–`1`; if you look from a distance `opt lod on` (4–36× fewer frames) |
| FPS drops to single digits while moving, recovers when still | `opt hidemode item` (cheaper hiding and showing) |
| Model edges flicker missing | raise `opt margin` (2–3) |
| Delay when walking round to another face | `opt preshow 0.5`–`1.0` |
| Updates late, then replayed too fast | `opt lag 80` (measures the client's backlog and holds back); then `opt tiles 2500` or `opt adapt on` |
| Some tiles update a moment late and are missing for a moment | `opt bundle on` (applies one render job's maps together) |
| Tracking wobbles when moving close (the picture looks late, then stops) | `opt parallax on` (keeps the maps on the real camera between updates; needs the updated pack) |
| The model breaks apart for a moment with `parallax` on | Switch `opt parallax off` and compare with the same movement. If only ON does it, lower the value (`opt parallax 0.5`). A `/glbbox profile` right after it happens is a clue too |
| Kicked with `keepalive timeout` (x36 etc.) | `opt inflight` (on by default, 4096 KB). On a local server `network-compression-threshold=-1` in `server.properties` also helps |
| Much heavier when walking across a corner | More maps are visible (two or three faces instead of one). `opt hidemode item`, `opt tiles 1500`, or a lower mode (x25, x16) |
| Only tracking while moving is choppy | `opt minchange 40` (fewer updates); if not enough, use a lower mode (x9…) |
| Things go wrong with the GPU renderer | `opt tiles 2500` or `opt adapt on`; if they fight over the GPU, `opt gpuduty 0.25` and `quality <box> ss 1` |
| Server ticks hitch | lower `opt toggles` (e.g. 150) |
| Want to isolate the cause | `opt reset`, then switch them on one by one and compare FPS |

`/glbbox stats <box>` also shows `data queued for the connection` (queued amount, jobs held back) and, with `opt lag` on, `client lag`. It shows numbers for each: `client load` (map updates per second), `frames shown to viewer`, and `frame show/hide` (server time spent). Background: [resource pack manual](RESOURCEPACK.en.md#7-load-and-settings).

## Configuration

`plugins/GLBBox/config.yml` is fully commented. Apply changes with `/glbbox reload`.

| Key | Default | Meaning |
|---|---|---|
| `render.backend` | cpu | `cpu` or `gpu` (OpenCL); `/glbbox render` saves here |
| `render.scheduler-ms` | 4 | How often a render job may start (ms, 1–10, needs a restart). The real update rate snaps to `1000 / (n × this)` (with 4 ms: 250, 125, 83, 62, 50 … per second). Smaller fits better when you raise fps above 60 |
| `render.fps` | 30 | Max updates per second per box (1–240) |
| `render.threads` | 0 | Worker threads; 0 = half of the cores (max 8) |
| `render.view-distance` | 30 | Players farther than this get nothing |
| `render.supersampling` | 2 | n×n samples per map pixel (1–4) |
| `render.motion-supersampling` / `motion-speed` | 1 / 1.5 | Samples used while the viewer moves faster than `motion-speed` blocks/s |
| `render.dither.*` | 0.10–0.65 | Dither strength near/far |
| `render.prediction.*` | on | Eye prediction |
| `render.hide-empty-frames` | false | In upscaled boxes, hide frames of empty tiles from each viewer (big client FPS gain) |
| `render.hide-empty-margin` | 3 | Tiles around a picture tile that keep their frame (0–8) |
| `render.fps-lod` | 24 / 40 blocks → ½, ¼ | Lower update rate for distant viewers |
| `frames.orientation.<face>` | none | Per-face rotate/mirror correction |

### Check orientation once

Run `/glbbox debug <name> on` after creating a box and verify on all six faces that: the face letter (N/S/W/E/D/U) reads upright, the arrow points up, and every tile has a small black square at its top-left.
If a face is off, adjust `frames.orientation.<face>` (`rotate` 0–3, `mirror`), then `/glbbox reload` and `/glbbox refresh <name>`.

## Performance and quality

Measured on the author's machine (one player, `render.fps: 60`, supersampling 2); yours will differ.

| | |
|---|---|
| Render job time | ~17 ms average (9 tiles per job) |
| Job interval | ~20 ms average (~50 Hz) |
| Eye estimate error while moving | ~0.014–0.019 blocks (95th percentile) |

**Getting closer will always look coarser.** Maps have a fixed 128 px per block, so one map pixel subtends about `0.45° / d` for a viewer at distance `d` blocks from the window.
Big boxes are viewed from farther away and look smooth. See [HOW_IT_WORKS.md](HOW_IT_WORKS.md#10-画質の限界) (Japanese) for the numbers.

### Upscale example

On the author's machine (Ryzen 5 3600 / RTX 3070, one player, x36 3×3×3, ~56k-triangle model):

| | |
|---|---|
| Render job | CPU ~105 ms / GPU ~18–23 ms |
| Frames the client sees | ~250 of 1,944 (`render.hide-empty-frames`) |
| Server heap | 1 GB → frequent full GCs and late updates; 4–6 GB fixed it |

## All upscale modes

| Mode | N×N | Density | Maps (= frames) for 3×3×3 |
|---|---|---|---|
| standard | 1×1 | 128 px/block | 54 |
| `x4` | 2×2 | 256 px/block | 216 |
| `x9` | 3×3 | 384 px/block | 486 |
| `x16` | 4×4 | 512 px/block | 864 |
| `x25` | 5×5 | 640 px/block | 1,350 |
| `x36` (hyper) 🔒 | 6×6 | 768 px/block | 1,944 |
| `x49` 🔒 | 7×7 | 896 px/block | 2,646 |
| `x64` 🔒 | 8×8 | 1,024 px/block | 3,456 |
| `x81` 🔒 | 9×9 | 1,152 px/block | 4,374 |
| `x100` 🔒 | 10×10 | 1,280 px/block | 5,400 |
| `x121` 🔒 | 11×11 | 1,408 px/block | 6,534 |
| `x144` 🔒 | 12×12 | 1,536 px/block | 7,776 |
| `x169` 🔒 | 13×13 | 1,664 px/block | 9,126 |
| `x196` 🔒 | 14×14 | 1,792 px/block | 10,584 |
| `x225` 🔒 | 15×15 | 1,920 px/block | 12,150 |
| `x256` 🔒 | 16×16 | 2,048 px/block | 13,824 |
| `x289` 🔒 | 17×17 | 2,176 px/block | 15,606 |
| `x324` 🔒 | 18×18 | 2,304 px/block | 17,496 |
| `x361` 🔒 | 19×19 | 2,432 px/block | 19,494 |
| `x400` 🔒 | 20×20 | 2,560 px/block | 21,600 |
| `x441` 🔒 | 21×21 | 2,688 px/block | 23,814 |

x36 and above (🔒) draw many maps and are heavy, so they are locked by default (x36 runs, with some delay, in 3×3×3 on a PC about as capable as the author's, and is fine combined with `dynamic`; x49 and above are heavier still). `/glbbox unlock` makes them usable. x49 and above have not been run in the game.

## Troubleshooting

- **Missing frames**: `/glbbox info <name>` should show `frames=54/54` (3×3×3). Otherwise run `/glbbox refresh <name>`.
- **Nothing visible**: check `fit` / `transform` (model outside the box?), `view-distance`, and `ERROR=` in `/glbbox info`.
- **Slow**: set `supersampling` to 1, lower `fps`, tune `render.threads`.
- **Shaky while moving**: in `/glbbox stats <name>`, "eye source" should read `packet-arrival timeline (exact)` and "job start interval" should be steady.
- Keep boxes at least 2 blocks apart (checked at creation). Frames are protected (breaking, rotating and taking maps is cancelled).
- **Upscaled box garbled or overlapping**: the resource pack is not active; see the [troubleshooting table](RESOURCEPACK.en.md#9-troubleshooting).
- **Upscaled box slow**: use `/glbbox render gpu`, give the server `-Xms4G -Xmx6G` or more, or pick a lower mode.
