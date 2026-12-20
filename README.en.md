# GLBBox

**A Paper plugin that turns a box of invisible item frames and transparent maps into a window onto a live, animated 3D model (GLB) inside Minecraft.**

The faces of a block cube are covered with invisible glow item frames holding transparent maps.
For every player, the plugin renders the **perspective projection seen from that player's eye position** into those maps and sends the result to that player only.
The maps then behave like a window: the model appears to float inside the box, and parallax is correct as you walk around it.

[日本語 README](README.md) · [Guide (commands and settings)](docs/GUIDE.en.md) · [How it works (Japanese)](docs/HOW_IT_WORKS.md) · [Upscale resource pack manual](docs/RESOURCEPACK.en.md)

> **⚠ Temporary workaround (item frame culling)**
>
> With some settings, Minecraft's built-in item frame culling can cut off part of the picture when you get close to a box.
> If that happens, load the `mapnocull` mod in `tools/` with Fabric to turn culling off.
> Its source is not published, but it is a very simple mod: have an AI or a decompiler read it and you should find nothing suspicious.
>
> This is only a **stopgap**: in theory it can also be fixed without any mod by arranging the frames more cleverly.

```
        eye E ·
              ╲  ← each map pixel is the colour where the ray from E through that pixel hits the model
   ┌───────────╲──────┐ ← map plane (1/128 block outside the box surface)
   │ ┌──────────╲───┐ │
   │ │  inside     ◆ │ │  ◆ = model
   │ └──────────────┘ │
   └──────────────────┘
```

## System overview

GLBBox works by having **the server (a Paper plugin) draw an image for each player's own viewpoint and send it as maps.** The client stays vanilla (a resource pack is used only for upscaling).

```
GLB model ─▶ 1 pose ─▶ 2 per-viewer projection and drawing ─▶ 3 send only what changed, as maps ─▶ the frames' maps
 (animated)  (bones,     (CPU or GPU, 128 px tiles)           (per player, ~50 Hz)                  (drawn by vanilla)
              morphs)               ▲
                       the player's eye position and look direction (with prediction)
```

| Part | Role | More |
|---|---|---|
| Box and frames | The faces of the box are covered with invisible glow item frames holding transparent maps. Once built, the frames do not move | [How it works, ch. 2](docs/HOW_IT_WORKS.md#2-箱額縁地図の構造) (Japanese) |
| Projection and drawing | From each player's eye, the model seen through the window is drawn. Tiles are 128×128 in the map palette. Drawn on the CPU or on the GPU (OpenCL) | [ch. 3–5](docs/HOW_IT_WORKS.md#3-透視投影), [ch. 15](docs/HOW_IT_WORKS.md#15-gpu-描画) |
| Per-player sending | Only the tiles that changed are sent, only to that player, at ~50 Hz — past the server's 20 Hz | [ch. 6, 7, 9](docs/HOW_IT_WORKS.md#6-プレイヤーごとの計算と送信) |
| Eye prediction | Draws for a slightly later eye position to cover latency and movement | [ch. 8](docs/HOW_IT_WORKS.md#8-視点予測) |
| Upscale | N×N maps per block. The resource pack's shader reads the header at the top of each map and re-places it | [ch. 14](docs/HOW_IT_WORKS.md#14-アップスケールとリソースパック) |
| Load reduction | Hide empty and unseen frames (`hide`, `tight`), coarser maps at a distance (`lod`, `dynamic`), fewer updates thanks to parallax correction (`parallax`), update caps (`tiles`, `lag`, `adapt`) | [Guide](docs/GUIDE.en.md#performance-tuning-glbbox-opt) |

**What to expect**: how heavy it gets is set by the **number of maps** the client draws (preparing the draw and rebuilding updated maps both grow with it). On the author's machine (Ryzen 5 3600 / RTX 3070), **x36 in a 3×3×3 box is the lowest line that still works at an acceptable level: the client runs at about 60 FPS and the maps update a little slower than that, with some delay.** With `dynamic x9 x36`, going to x36 only when you come close (e.g. `dist:1`), it is fine. For a 4×4×4 box, x16 is that lowest line. See the [Guide](docs/GUIDE.en.md#what-the-authors-machine-can-run-a-guide).

## Features

- **Plays GLB (glTF 2.0) as-is**: skinned animation, morph targets, PBR materials, textures.
- **Any box size**: 1 block or more per axis, no upper limit (default 3×3×3; height is bounded by the world), resizable at any time. Model size is configurable too.
- **Grounding**: `ground` aligns the model's feet with the floor of the box (robust against jumps and crouches).
- **Per-player rendering**: each viewer gets their own image computed from their own eye position, so any number of players can look at the same box without contradictions.
- **~50 Hz updates**: rendering and sending are decoupled from the 20 Hz server tick (up to 240 Hz configurable).
- **Quality when close**: exact per-pixel perspective projection, supersampling, trilinear mipmaps, OKLab palette matching, distance-adaptive ordered dithering.
- **Upscale (x4 – x441)**: covers each block face with 2×2 to 21×21 maps for up to 21× the pixel density (768 px/block). Uses a **resource pack** (not a mod). [Manual](docs/RESOURCEPACK.en.md)
- **GPU rendering (OpenCL)**: switch the renderer with one command.
- **Everything by command**: create the box, assign a model, control animation and quality, and read diagnostics, all with `/glbbox`.
- **MMD converter included**: `tools/mmd2glb.py` bakes a PMX model and a VMD motion into one animated GLB.

## Requirements

| | |
|---|---|
| Server | **Paper 26.1 or newer** (tested on 26.3 and 26.1.2) |
| Java | **Java 25** (same as Paper 26.x) |
| Client | Vanilla (no mods). The [resource pack](docs/RESOURCEPACK.en.md) is needed **only to view upscaled boxes** |
| GPU rendering (optional) | An OpenCL 1.2 GPU with 64-bit atomics (`cl_khr_int64_extended_atomics`) |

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

All commands, the settings and the recommended values are in the [Guide](docs/GUIDE.en.md).

## Upscale (needs the resource pack)

Maps are fixed at 128 px per block. **Upscale** covers each block face with **N×N maps** for N× the pixel density.

| Mode | N×N | Density | Maps (= frames) for 3×3×3 |
|---|---|---|---|
| standard | 1×1 | 128 px/block | 54 |
| `x4` | 2×2 | 256 px/block | 216 |
| `x9` | 3×3 | 384 px/block | 486 |
| `x16` | 4×4 | 512 px/block | 864 |
| `x25` | 5×5 | 640 px/block | 1,350 |
| `x36` (hyper) 🔒 | 6×6 | 768 px/block | 1,944 |

The full table up to x441 is in the [Guide](docs/GUIDE.en.md#all-upscale-modes).

🔒 **x36 and above are locked by default.** They draw many maps and are heavy, so they are locked by default (x36 runs, with some delay, in 3×3×3 on a PC about as capable as the author's, and is fine combined with `dynamic`; x49 and above are heavier still). While locked they are not offered in tab completion and are refused if typed. To use them, **an OP runs `/glbbox unlock`** (saved in `render.unlock-extreme`); `/glbbox unlock off` locks them again. Boxes that already use such a mode keep working.

```
/glbbox create fine glass size:3 x16     # choose at creation (x4 / x9 / x16 / x25; x36 and above need `/glbbox unlock`)
/glbbox density fine x25                 # switch later (frames are re-created)
/glbbox density fine                     # current level; density and map count of each level
```

**Every viewer needs the `glbbox_mapctl` resource pack** (not a mod: two shader files). Without it the maps overlap; with it, vanilla maps are unchanged.

- **Install**: put `glbbox_mapctl.zip` from the [Releases](../../releases) into `.minecraft/resourcepacks/`, or distribute it with `resource-pack=` in `server.properties`. See the [manual](docs/RESOURCEPACK.en.md#3-installing-it).
- **How it works**: item frames can only hang on the block lattice, so N×N frames are stacked in one cell. The first 9 pixels of every map hold a colour-coded **header** (which face, which grid size, which cell). The pack's vertex shader finds the header and re-places the quad at 1/N size. Maps without the header (vanilla) are drawn as usual. See chapter 14 of [HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md#14-アップスケールとリソースパック) (Japanese).
- **Check**: `/glbbox ctltest` shows four frames in one block; they should read `1 2 / 3 4` (`/glbbox ctltest clear` removes them).
- **Choosing a mode**: when the viewer moves, every tile with a picture is re-sent whole, so the client's throughput (~2,500–3,000 map updates/s here) is the limit. **x9 for walking around**, x25 / x36 for standing and looking ([manual](docs/RESOURCEPACK.en.md#7-load-and-settings)).
- **Load**: an x36 3×3×3 box has 1,944 frames. The plugin hides frames without a picture per viewer (`render.hide-empty-frames`); GPU rendering and a bigger server heap (`-Xms4G -Xmx6G` or more) are recommended. x25 / x36 are experimental. See the [manual](docs/RESOURCEPACK.en.md#7-load-and-settings).

## GPU rendering (OpenCL)

The CPU renders tiles by default. One command switches to the GPU:

```
/glbbox render gpu       # all boxes
/glbbox render cpu
/glbbox render status    # backend, GPU name, last frame time
```

- The choice is saved to `render.backend` in `config.yml` and kept across restarts.
- **Needs** an OpenCL 1.2 GPU driver (part of the usual NVIDIA / AMD / Intel drivers) with 64-bit atomics. Otherwise the reason is shown and the CPU stays active; a render-time error also falls back to the CPU.
- **How**: projection and triangle binning stay on the CPU; rasterisation, shading and palette conversion run on the GPU. Output matches the CPU path (< 0.01% differing pixels in tests); on a heavy model we measured about 30–40× one CPU thread (56k triangles, RTX 3070).
- OpenCL is called directly through Java 25's foreign function API; no extra libraries. Add `--enable-native-access=ALL-UNNAMED` to silence the startup warning.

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

## Limitations

- No fixed limit on box size; the height must fit the world, and frame counts grow with the area (and N² for upscale modes).
- Upscale modes need the resource pack on every viewer and are verified on the vanilla 26.3 client only ([compatibility](docs/RESOURCEPACK.en.md#8-compatibility)).
- Maps have no partial transparency; edges are decided by a coverage threshold.
- 244 colours (61 base colours × 4 shades).
- No Draco/meshopt compression, normal maps, WebP textures, cameras or lights in GLB.
- Item frames are only visible within the server's entity tracking range (default 32 blocks).
- Depends on Paper internals via reflection; falls back to a slower path on mismatch.
- Folia is untested.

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
  gpu/      OpenCL renderer (GpuRenderer, OpenCL called through the FFM API)
  command/  /glbbox
src/main/resources/dev/glbbox/gpu/render.cl   GPU kernels
resourcepack/  the upscale resource pack (shaders) and scripts to build and verify it
tools/      mmd2glb.py (PMX + VMD → GLB)
docs/       the guide (GUIDE), explanations (HOW_IT_WORKS), the resource pack manual (RESOURCEPACK) and sample images
```

## Documentation

| To read about | Document |
|---|---|
| All commands, the `opt` settings, recommended values, how to look things up by symptom, `config.yml`, troubleshooting | [docs/GUIDE.en.md](docs/GUIDE.en.md) (Guide) |
| The projection maths, the drawing flow, per-player sending, eye prediction, how the 20 Hz wall was passed, how upscale works, GPU rendering | [docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) (Japanese) |
| Installing the resource pack, its settings and compatibility | [docs/RESOURCEPACK.en.md](docs/RESOURCEPACK.en.md) |

## License

AGPL-3.0 (see [LICENSE](LICENSE)).
Respect the terms of use of any GLB / MMD assets you load.

## About Predecessors

This project was inspired by the earlier work of those who have explored showing 3D visuals in Minecraft with maps and item frames.
It is made with respect for their work.

If you have any concerns or if anything bothers you, please contact me on [X (@sns_oisii)](https://x.com/sns_oisii).
I will look into it and respond sincerely.
