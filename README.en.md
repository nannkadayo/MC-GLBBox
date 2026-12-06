# GLBBox

**A Paper plugin that turns a box of invisible item frames and transparent maps into a window onto a live, animated 3D model (GLB) inside Minecraft.**

The faces of a block cube are covered with invisible glow item frames holding transparent maps.
For every player, the plugin renders the **perspective projection seen from that player's eye position** into those maps and sends the result to that player only.
The maps then behave like a window: the model appears to float inside the box, and parallax is correct as you walk around it.

[日本語 README](README.md) · [How it works (Japanese)](docs/HOW_IT_WORKS.md)

```
        eye E ·
              ╲  ← each map pixel is the colour where the ray from E through that pixel hits the model
   ┌───────────╲──────┐ ← map plane (1/128 block outside the box surface)
   │ ┌──────────╲───┐ │
   │ │  inside     ◆ │ │  ◆ = model
   │ └──────────────┘ │
   └──────────────────┘
```

## Features

- **Plays GLB (glTF 2.0) as-is**: skinned animation, morph targets, PBR materials, textures.
- **Any box size**: 1–8 blocks per axis (default 3×3×3), resizable at any time. Model size is configurable too.
- **Grounding**: `ground` aligns the model's feet with the floor of the box (robust against jumps and crouches).
- **Per-player rendering**: each viewer gets their own image computed from their own eye position, so any number of players can look at the same box without contradictions.
- **~50 Hz updates**: rendering and sending are decoupled from the 20 Hz server tick (up to 60 Hz configurable).
- **Quality when close**: exact per-pixel perspective projection, supersampling, trilinear mipmaps, OKLab palette matching, distance-adaptive ordered dithering.
- **Everything by command**: create the box, assign a model, control animation and quality, and read diagnostics, all with `/glbbox`.
- **MMD converter included**: `tools/mmd2glb.py` bakes a PMX model and a VMD motion into one animated GLB.

## Requirements

| | |
|---|---|
| Server | **Paper 26.1 or newer** (tested on 26.3 and 26.1.2) |
| Java | **Java 25** (same as Paper 26.x) |
| Client | Vanilla (no mods) |

> **Note:** For fast sending, the plugin uses reflection on Paper's Mojang-mapped internals. On an unexpected version it falls back to `Player#sendMap`, which is slower.
> Check `fallbackSends` in `/glbbox stats <box>`.

## Install

1. Download `GLBBox-1.0.0.jar` from the Releases page, or [build it yourself](#build).
2. Put it into `plugins/` and start the server.
3. Put `.glb` files into `plugins/GLBBox/models/` (a `sample_cube.glb` is generated on first start).

## Quick start

Run in-game while looking at where the box should go (OP required):

```
/glbbox create demo                      # 3×3×3 box (glass) with 54 frames at the block you look at
/glbbox model demo sample_cube.glb       # assign a GLB; playback starts immediately
/glbbox anim demo list
/glbbox anim demo set Walk
/glbbox anim demo speed 1.5
/glbbox transform demo rotate 90         # yaw pitch roll
/glbbox quality demo ss 3                # supersampling 1-4
```

A big box with the model standing on the floor:

```
/glbbox create stage glass size:6x8x6    # width x height x depth
/glbbox model stage miku_dance.glb
/glbbox ground stage                     # + lifts, - sinks (in blocks)
```

From the console: `glbbox create <name> <block|air> <x> <y> <z> <world>` (x,y,z = minimum corner).

## Dancing MMD models

`tools/mmd2glb.py` converts a PMX model plus a VMD motion into one animated GLB. Pure Python 3 standard library.

```
python tools/mmd2glb.py model.pmx motion.vmd out.glb
python tools/mmd2glb.py model.pmx motion.vmd out.glb --seconds 20 --start 5 --fps 30 --scale 0.08 --tex-max 1024
```

- Supported: PMX 2.0/2.1 vertices, materials, bones (including IK and append/"fuyo" transforms), VMD bone keyframes with Bezier interpolation, TGA/BMP/PNG textures.
- **Not supported**: physics (hair and skirts stay rigid), morphs, sphere/toon maps. SDEF is approximated as BDEF2.
- To get swaying hair and skirts, bake the physics in Blender (mmd_tools) and export a GLB from there.
- **Licensing**: MMD models and motions have their own terms of use. Do not commit them to this repository; check the creators' terms.

## Commands

Permission `glbbox.admin` (default: OP). Aliases: `/gbox`, `/glb`.

| Command | Description |
|---|---|
| `/glbbox create <name> [block\|air] [size:WxHxD\|size:N] [x y z [world]]` | Create a box (default: where you look). `air` creates a hollow "hologram" |
| `/glbbox resize <name> <w> <h> <d>` | Resize later (keeps horizontal centre and floor height, reuses maps, refits the model) |
| `/glbbox ground <name> [offset]` | Put the feet on the floor; positive lifts, negative sinks |
| `/glbbox remove <name>` | Remove box and frames |
| `/glbbox model <name> <file\|none>` / `models` | Assign / unassign a GLB; list GLBs |
| `/glbbox anim <name> list \| set <name\|n\|none> \| play \| pause \| stop \| speed <x> \| loop <true\|false> \| time <s>` | Animation control |
| `/glbbox fit <name> <anim\|static\|none> [size\|auto]` | Model size (longest side in blocks); `auto` fits one pose to 95% of the box |
| `/glbbox transform <name> scale <x> \| offset <x y z> \| rotate <yaw pitch roll> \| align <center\|ground> \| reset` | Fine placement |
| `/glbbox quality <name> ss <1-4> \| dither <0-2> \| fps <1-60> \| background <#RRGGBB\|none> \| reset` | Per-box quality |
| `/glbbox info <name>` / `list` / `tp <name>` / `refresh <name>` / `reload` | Info, list, teleport, respawn frames, reload config and models |
| `/glbbox stats <name>` | Diagnostics: update interval, job time, eye-estimate error, packets sent |
| `/glbbox predict [ticks]` / `predict tap <ticks>` | Temporarily adjust eye prediction |
| `/glbbox debug <name> [on\|off]` | Orientation test pattern |
| `/glbbox snapshot <name> [x y z]` | Write the faces visible from a position to PNG |

## Configuration

`plugins/GLBBox/config.yml` is fully commented. Apply changes with `/glbbox reload`.

| Key | Default | Meaning |
|---|---|---|
| `render.fps` | 30 | Max updates per second per box (1–60) |
| `render.threads` | 0 | Worker threads; 0 = half of the cores (max 8) |
| `render.view-distance` | 30 | Players farther than this get nothing |
| `render.supersampling` | 2 | n×n samples per map pixel (1–4) |
| `render.motion-supersampling` / `motion-speed` | 1 / 1.5 | Samples used while the viewer moves faster than `motion-speed` blocks/s |
| `render.dither.*` | 0.10–0.65 | Dither strength near/far |
| `render.prediction.*` | on | Eye prediction |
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
Big boxes are viewed from farther away and look smooth. See [HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md#10-画質の限界) (Japanese) for the numbers.

## Limitations

- 1–8 blocks per axis (up to 64 map tiles per face).
- Maps have no partial transparency; edges are decided by a coverage threshold.
- 244 colours (61 base colours × 4 shades).
- No Draco/meshopt compression, normal maps, WebP textures, cameras or lights in GLB.
- Item frames are only visible within the server's entity tracking range (default 32 blocks).
- Depends on Paper internals via reflection; falls back to a slower path on mismatch.
- Folia is untested.

## Troubleshooting

- **Missing frames**: `/glbbox info <name>` should show `frames=54/54` (3×3×3). Otherwise run `/glbbox refresh <name>`.
- **Nothing visible**: check `fit` / `transform` (model outside the box?), `view-distance`, and `ERROR=` in `/glbbox info`.
- **Slow**: set `supersampling` to 1, lower `fps`, tune `render.threads`.
- **Shaky while moving**: in `/glbbox stats <name>`, "eye source" should read `packet-arrival timeline (exact)` and "job start interval" should be steady.
- Keep boxes at least 5 blocks apart. Frames are protected (breaking, rotating and taking maps is cancelled).

## Build

You need **JDK 25** (e.g. [Eclipse Temurin](https://adoptium.net/)). The Gradle wrapper downloads Gradle itself.
If you see `Gradle requires JVM 17 or later to run. Your build is currently configured to use JVM 8`, point `JAVA_HOME` at JDK 25.

Windows (PowerShell):

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-25"
.\gradlew.bat build
```

Linux / macOS:

```sh
export JAVA_HOME=/path/to/jdk-25
./gradlew build
```

The jar is `build/libs/GLBBox-1.0.0.jar`. `build` also runs the tests (analytic projection tests, palette checks, geometry checks, eye-prediction simulation).

```sh
./gradlew test
./gradlew renderDemo -Pglb=path/to/model.glb -Pout=outdir   # render a GLB offline to PNG
./gradlew viewSim -Pglb=model.glb -Pout=dir -Pbox=6 -Pdist="6 3 1.5"   # what a player sees through the window
```

The first build takes a few minutes (downloads). Building inside a synced folder such as OneDrive can be slow or hit file locks.

## Layout

```
src/main/java/dev/glbbox/
  glb/      GLB loading (GlbLoader), skin/morph/animation evaluation (GlbPose)
  render/   projection (FaceView), tile rasteriser and shader (TileRenderer), palette, face geometry
  box/      box creation/management, per-player rendering and sending (BoxRuntime),
            eye prediction (EyePredictor, MotionTaps), fast sender (FastMapSender)
  command/  /glbbox
tools/      mmd2glb.py (PMX + VMD → GLB)
docs/       explanations and sample images
```

## License

Not set yet. Add a `LICENSE` file before publishing.
Respect the terms of use of any GLB / MMD assets you load.

## About Predecessors

This project was inspired by the earlier work of those who have explored showing 3D visuals in Minecraft with maps and item frames.
It is made with respect for their work.

If you have any concerns or if anything bothers you, please contact me on [X (@sns_oisii)](https://x.com/sns_oisii).
I will look into it and respond sincerely.
