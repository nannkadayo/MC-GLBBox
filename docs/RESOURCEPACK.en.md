# Upscale resource pack `glbbox_mapctl` – manual

GLBBox's **upscale modes** (x4 / x9 / x16 / x25 / x36) need this resource pack on every client that looks at such a box.
It is **not a mod**: just two shader files in an ordinary resource pack.

[日本語](RESOURCEPACK.md) · [README](../README.en.md) · [How it works (Japanese)](HOW_IT_WORKS.md#14-アップスケールとリソースパック)

- [1. When you need it](#1-when-you-need-it)
- [2. Getting the pack](#2-getting-the-pack)
- [3. Installing it](#3-installing-it)
- [4. Check that it works](#4-check-that-it-works)
- [5. Modes](#5-modes)
- [6. Creating and switching boxes](#6-creating-and-switching-boxes)
- [7. Load and settings](#7-load-and-settings)
- [8. Compatibility](#8-compatibility)
- [9. Troubleshooting](#9-troubleshooting)
- [10. What is inside, and how it is verified](#10-what-is-inside-and-how-it-is-verified)

---

## 1. When you need it

| Box mode | Resource pack |
|---|---|
| Standard (lv1: one map per block face, 128 px) | **not needed** |
| Upscale (x4 / x9 / x16 / x25 / x36) | **needed** (every viewer) |

A vanilla map is always drawn one block wide; it cannot be made smaller. An upscaled box covers each block face with
**2×2 to 6×6 maps**. The pack's vertex shader shrinks and re-places the map quads. **Without the pack the maps of a block overlap at full size** and the picture is garbled.

With the pack installed, **vanilla maps (normal frames, maps in hand) are unchanged.** The shader only acts when a map carries the GLBBox header in its first pixels.

## 2. Getting the pack

**A. From a release**: download `glbbox_mapctl.zip` from the [Releases](../../../releases) page.

**B. Build it yourself** (Python 3, standard library only):

```sh
python resourcepack/build_pack.py
```

This writes `resourcepack/glbbox_mapctl.zip` and prints its **SHA-1** (needed when the server distributes the pack).
If you zip it by hand, the *contents* of the `glbbox_mapctl` folder must sit at the top level of the zip (`pack.mcmeta` at the root).

## 3. Installing it

### A. Each player installs it

1. Put `glbbox_mapctl.zip` into `.minecraft/resourcepacks/`.
2. Options → Resource Packs → move it to the active side.
3. When combined with other packs, put it **above** them (higher priority); otherwise a pack with the same files wins (see §9).

### B. The server distributes it

```properties
resource-pack=https://example.com/glbbox_mapctl.zip
resource-pack-sha1=<the 40-digit value printed by build_pack.py, lower case>
require-resource-pack=true
resource-pack-prompt={"text":"Needed for GLBBox upscaled boxes"}
```

- The URL must be a **direct download** of the zip (a release asset link works).
- Every rebuilt zip has a new SHA-1. Update `resource-pack-sha1` each time, or clients may keep a stale cache or refuse it.
- `require-resource-pack=true` disconnects players who decline. Use it only when upscaled boxes are the point of the server.

## 4. Check that it works

With the pack enabled:

```
/glbbox ctltest
```

Four frames appear in one block. You should see the numbers **laid out 2×2 (`1 2 / 3 4`)**. If they overlap, the pack is not active (§9).
Clean up with `/glbbox ctltest clear`. Then try a real box:

```
/glbbox create fine glass size:3 x4
/glbbox model fine sample_cube.glb
```

## 5. Modes

"N×N" is the number of maps along each axis of a block face.

| Name | Level | N×N | Density | Maps for a 3×3×3 box | Frames |
|---|---|---|---|---|---|
| standard | lv1 | 1×1 | 128 px/block | 54 | 54 |
| x4 | lv2 | 2×2 | 256 px/block | 216 | 216 |
| x9 | lv5 | 3×3 | 384 px/block | 486 | 486 |
| x16 | lv3 | 4×4 | 512 px/block | 864 | 864 |
| x25 | lv6 | 5×5 | 640 px/block | 1,350 | 1,350 |
| x36 (hyper) | lv4 | 6×6 | 768 px/block | 1,944 | 1,944 |

- One map = one item frame, so the numbers are also frame counts.
- `/glbbox density <box>` lists the options for your box size.
- The level numbers keep the old `lv:2`–`lv:4` meanings (x4 / x36 / x16) for compatibility. Prefer the names (`x16`, …).
- Bigger modes cost more on both server and client. x25 and x36 are experimental.

## 6. Creating and switching boxes

```
/glbbox create <name> [block|air] [size:WxHxD] x4|x9|x16|x25|x36 [x y z [world]]
/glbbox density <name> x16        # switch later (all frames are re-created)
/glbbox density <name>            # current level, and density/map count of every level
```

`lv:N` and `hyper` (= x36) also work. Keep other boxes at least **2 blocks** away (frames hang one block outside the box; creation refuses overlaps).

## 7. Load and settings

### Choosing a mode (the biggest lever)

For every map update the client **rebuilds the whole 128×128 texture**, however few pixels changed. When the viewer moves, almost every tile that shows something changes on every update, so while moving: **updates per second = (textures the client can rebuild per second) ÷ (tiles with a picture)**. When the viewer stands still, only the tiles of the moving parts change.

Rough figures on the author's machine (Ryzen 5 3600 / RTX 3070, a humanoid model filling the box). The client handled about 2,500–3,000 updates/s; above ~4,000/s updates piled up and played back late and too fast. Yours will differ.

| Mode | Tiles with a picture (approx.) | Updates/s while the viewer moves | Use |
|---|---|---|---|
| standard | a handful | 60+ | anywhere |
| x4 | ~40 | 60+ | close-up demos |
| x9 | ~40–70 | ~40–60 | **for walking around; smooth even on the CPU renderer** |
| x16 | ~70 | ~35–40 | a bit finer |
| x25 / x36 | ~110–160 | ~15–25 | **for standing and looking** (smooth while you stand still) |

Walking around: **x9**. Standing and admiring: x25 / x36. When unsure, start with x9.

An x36 3×3×3 box has 1,944 frames. Countermeasures built in:

### Hide frames that have no picture

`render.hide-empty-frames` (default `false`; try it with `/glbbox opt hide on`): each viewer only gets the frames of tiles that show something, plus a margin; the rest are hidden for that viewer only.
The client then draws a fraction of the frames, and FPS rises a lot. Map data is still sent for hidden frames, so a returning frame shows the current picture immediately.

| Setting | Default | Meaning |
|---|---|---|
| `render.hide-empty-frames` | `false` | Hide frames of empty tiles from the viewer |
| `render.hide-empty-margin` | `3` | Tiles around a picture tile that keep their frame (0–8). Larger = less lag at the picture's edge, more frames |
| `render.client-tile-budget` | `0` (off) | Max map updates per second sent to one viewer. Every update makes the client rebuild a 128×128 texture; thousands per second can stall it. Try 3000–8000. Change with `/glbbox render budget <n\|off>`; `/glbbox stats` shows the real rate under `client load` |
| `render.frame-toggles-per-tick` | `300` | Max frames shown per tick and viewer (hiding: half of it). Smaller = fewer server hitches, but frames take longer to appear after walking round to a face |
| `render.adaptive-rate` | `false` | Slow the updates down automatically when the client falls behind (its end-of-tick packets get late), so updates cannot pile up and replay too fast. `/glbbox opt adapt on` |
| `render.bundle-updates` | `false` | Send all the maps of one render job as one bundle packet. The client applies them together, so some tiles are not late/missing for a moment (`/glbbox opt bundle on`) |
| `render.max-inflight-kb` | `4096` (0 = no limit) | Map data handed to the connection but not yet flushed to its socket, in KB. While above it, no new render job starts for that player. Prevents `keepalive timeout` kicks from sending too much (`/glbbox opt inflight`) |
| `render.client-lag-limit` | `0` (off) | While the client answers a ping later than this (ms), no new render job starts. Prevents "late, then suddenly very fast". Try 80 (`/glbbox opt lag 80`) |
| `render.gpu-duty` | `0` (no limit) | With the GPU backend, the share (0–1) of time our rendering may use the GPU; for when the game and the renderer fight over it. `/glbbox opt gpuduty 0.25` |
| `render.hide-preshow-distance` | `0.75` | While the viewer is within this many blocks of a face's plane (or is clearly heading for it and will cross it within ~0.35 s, from at most 1.5 blocks away), that face's frames stay shown even without a picture, so walking round to it needs no frame spawns (0–32). Large values show many more frames and cost FPS |

`/glbbox stats <box>` shows `frames shown to viewer: N / total`.

### Use GPU rendering

x16 and above produce many tiles; the CPU backend lags. Use `/glbbox render gpu` (saved to `render.backend`, kept across restarts).
On the author's machine (Ryzen 5 3600 / RTX 3070, x36 3×3×3, ~56k-triangle model) one render job takes ~105 ms on the CPU and ~18–23 ms on the GPU.

### Give the server memory

Many frames and maps need heap. With a small heap you get **frequent full GCs**, late map updates and stalled ticks. For x16 and above:

```
java -Xms4G -Xmx6G -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -jar paper.jar --nogui
```

(With 1 GB we measured several full GCs per second at x36.)

## 8. Compatibility

| | Status |
|---|---|
| Vanilla 26.3 client | verified |
| Other versions | **untested.** The shader is based on 26.3's `text` core shader; the included files (`minecraft:fog.glsl`, …) differ between versions |
| Sodium / Iris / OptiFine, shader packs | **untested.** Anything that replaces the `text` shader may conflict |
| Bedrock / Geyser | **not supported** (Java shaders do not apply) |
| Other resource packs | Packs that also contain `core/text.vsh` / `text.fsh` conflict. Put GLBBox's pack **above** them; then their `text` changes no longer apply |

`pack.mcmeta` targets 26.3. A "pack made for an older/newer version" warning on other versions is harmless if the pack loads, but behaviour is not guaranteed.

## 9. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| Maps overlap at full block size | The pack is not active. Check it is enabled and above other packs; test with `/glbbox ctltest`. After changing packs press **F3 + T** |
| `ctltest` is 2×2 but the box is garbled | Re-create its frames: `/glbbox refresh <box>` |
| A little notch/colour at the top-left of each map | Old pack. Replace with the latest `glbbox_mapctl.zip`, F3 + T |
| Some maps missing or late | Raise `render.hide-empty-margin` (e.g. 5); check render time in `/glbbox stats` |
| Low FPS | Use a lower mode, keep `hide-empty-frames` on, use GPU rendering |
| Slow updates | `/glbbox render status` (GPU?), more server heap, `/glbbox quality <box> fps 60` |
| Missing frames | `/glbbox info <box>`: `frames=` should be `total/total`; otherwise `/glbbox refresh <box>` |
| Many `summon` lines in the server log | x16+ stack frames with the same facing; where Paper refuses, the plugin uses the console `/summon`. Harmless |

## 10. What is inside, and how it is verified

```
glbbox_mapctl/
  pack.mcmeta
  assets/minecraft/shaders/core/
    text.vsh      vertex shader: finds the header, re-places the quad
    text.fsh      fragment shader: hides the header pixels
```

Only the vanilla `text` core shader is changed (maps are drawn with it; so are text and name tags, which come out **identical to vanilla** because they carry no header).
`resourcepack/simulate_mapctl.py` re-implements the shader maths in Python and checks ~86,000 combinations (6 frame facings × display facings × grid sizes × random positions × cameras): the re-placed quad must be the right small square with the vanilla winding order, and maps without a valid header must stay untouched.

```sh
python -I resourcepack/simulate_mapctl.py
```

The header format and the maths are explained in chapter 14 of [HOW_IT_WORKS.md](HOW_IT_WORKS.md#14-アップスケールとリソースパック) (Japanese).
