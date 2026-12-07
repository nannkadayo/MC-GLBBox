package dev.glbbox.command;

import dev.glbbox.GlbBoxPlugin;
import dev.glbbox.box.BoxData;
import dev.glbbox.box.BoxManager;
import dev.glbbox.box.BoxRuntime;
import dev.glbbox.glb.GlbModel;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** /glbbox ... : create boxes, assign GLB models, control playback and quality. */
public final class GlbBoxCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBS = List.of("help", "create", "remove", "list", "info", "models", "model", "anim",
            "fit", "transform", "quality", "debug", "refresh", "tp", "reload", "stats", "snapshot", "predict", "resize", "ground");
    private static final List<String> NEEDS_BOX = List.of("remove", "info", "model", "anim", "fit", "transform", "quality",
            "debug", "refresh", "tp", "stats", "snapshot", "resize", "ground");
    private static final List<String> CUBE_MATERIALS = List.of("glass", "air", "black_stained_glass", "tinted_glass",
            "light_gray_stained_glass", "black_concrete", "white_concrete", "stone", "barrier");

    private final GlbBoxPlugin plugin;

    public GlbBoxCommand(GlbBoxPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ messages

    private static void ok(CommandSender s, String m) { s.sendMessage(Component.text(m, NamedTextColor.GREEN)); }
    private static void err(CommandSender s, String m) { s.sendMessage(Component.text(m, NamedTextColor.RED)); }
    private static void info(CommandSender s, String m) { s.sendMessage(Component.text(m, NamedTextColor.GRAY)); }
    private static void head(CommandSender s, String m) { s.sendMessage(Component.text(m, NamedTextColor.GOLD)); }

    private void help(CommandSender s) {
        head(s, "=== GLBBox ===");
        String[] lines = {
                "/glbbox create <名前> [ブロック|air] [size:幅x高x奥|size:N] [x y z [ワールド]]  箱と額縁を作成(既定3x3x3、上限なし、視線の先に設置)",
                "/glbbox resize <名前> <幅> <高さ> <奥行>   箱の大きさを後から変更 (1つだけ指定すると立方体)",
                "/glbbox ground <名前> [補正]            足を床に接地 (補正: +で浮かす / -で沈める、ブロック単位)",
                "/glbbox model <名前> <ファイル|none>   plugins/GLBBox/models/ のGLBを割り当て",
                "/glbbox models                         利用可能なGLB一覧",
                "/glbbox anim <名前> list|set <名前|none>|play|pause|stop|speed <x>|loop <true|false>|time <秒>",
                "/glbbox fit <名前> <anim|static|none> [サイズ|auto]   収め方とモデルの大きさ(ブロック数。autoは1ポーズが箱いっぱいになる大きさ)",
                "/glbbox transform <名前> scale <x> | offset <x y z> | rotate <yaw pitch roll> | align <center|ground> | reset",
                "/glbbox quality <名前> ss <1-4> | dither <0-2> | fps <1-60> | background <#RRGGBB|none> | reset",
                "/glbbox debug <名前> [on|off]          向き確認用のテストパターン",
                "/glbbox predict [ticks]               視点先読みの量を一時変更(動いたときのずれ調整。config: render.prediction.ticks)",
                "/glbbox snapshot <名前> [x y z]       視点から見える面をPNGに書き出し (plugins/GLBBox/snapshots/)",
                "/glbbox info|stats|tp|refresh|remove <名前>",
                "/glbbox list / reload",
        };
        for (String l : lines) info(s, l);
    }

    // ------------------------------------------------------------------ execution

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!s.hasPermission("glbbox.admin")) {
            err(s, "権限がありません (glbbox.admin)");
            return true;
        }
        if (a.length == 0 || a[0].equalsIgnoreCase("help")) {
            help(s);
            return true;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        try {
            switch (sub) {
                case "create" -> create(s, a);
                case "list" -> list(s);
                case "models" -> models(s);
                case "reload" -> reload(s);
                case "predict" -> predict(s, a);
                default -> {
                    if (!SUBS.contains(sub)) {
                        err(s, "不明なサブコマンドです。/glbbox help");
                        return true;
                    }
                    if (a.length < 2) {
                        err(s, "箱の名前を指定してください。/glbbox help");
                        return true;
                    }
                    BoxRuntime b = plugin.boxes().get(a[1]);
                    if (b == null) {
                        err(s, "箱 '" + a[1] + "' が見つかりません。/glbbox list");
                        return true;
                    }
                    switch (sub) {
                        case "remove" -> remove(s, b);
                        case "info" -> infoCmd(s, b);
                        case "stats" -> {
                            head(s, "診断 '" + b.data.name + "' (動きながら実行すると、更新間隔のばらつきが分かります)");
                            for (String l : b.statsLines()) info(s, " " + l);
                        }
                        case "model" -> model(s, b, a);
                        case "anim" -> anim(s, b, a);
                        case "fit" -> fit(s, b, a);
                        case "transform" -> transform(s, b, a);
                        case "quality" -> quality(s, b, a);
                        case "debug" -> debug(s, b, a);
                        case "refresh" -> refresh(s, b);
                        case "tp" -> tp(s, b);
                        case "resize" -> resize(s, b, a);
                        case "ground" -> ground(s, b, a);
                        case "snapshot" -> snapshot(s, b, a);
                        default -> help(s);
                    }
                }
            }
        } catch (NumberFormatException e) {
            err(s, "数値が不正です: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            err(s, e.getMessage());
        }
        return true;
    }

    private void create(CommandSender s, String[] a) {
        if (a.length < 2) {
            err(s, "使い方: /glbbox create <名前> [ブロック|air] [x y z [ワールド]]");
            return;
        }
        String name = a[1];
        String material = "glass";
        int sx = 3, sy = 3, sz = 3;
        int pos = 2;
        while (a.length > pos && !isInt(a[pos])) {
            String t = a[pos++];
            if (t.toLowerCase(Locale.ROOT).startsWith("size:")) {
                int[] dims = parseSize(t.substring(5));
                sx = dims[0]; sy = dims[1]; sz = dims[2];
            } else {
                material = t;
            }
        }
        World w;
        int ix, iy, iz;
        if (a.length >= pos + 3) {
            ix = Integer.parseInt(a[pos]);
            iy = Integer.parseInt(a[pos + 1]);
            iz = Integer.parseInt(a[pos + 2]);
            if (a.length > pos + 3) {
                w = Bukkit.getWorld(a[pos + 3]);
                if (w == null) throw new IllegalArgumentException("ワールドが見つかりません: " + a[pos + 3]);
            } else if (s instanceof Player p) {
                w = p.getWorld();
            } else {
                throw new IllegalArgumentException("コンソールからはワールド名も指定してください");
            }
        } else if (s instanceof Player p) {
            w = p.getWorld();
            RayTraceResult hit = p.rayTraceBlocks(30);
            if (hit != null && hit.getHitBlock() != null && hit.getHitBlockFace() != null) {
                Block cell = hit.getHitBlock().getRelative(hit.getHitBlockFace());
                ix = cell.getX() - sx / 2;
                iz = cell.getZ() - sz / 2;
                iy = hit.getHitBlockFace() == BlockFace.DOWN ? cell.getY() - sy + 1 : cell.getY();
            } else {
                Location l = p.getLocation();
                Vector d = l.getDirection().setY(0);
                if (d.lengthSquared() < 1e-6) d = new Vector(0, 0, 1);
                d.normalize().multiply(2 + Math.max(sx, sz) / 2.0 + 1);
                ix = (int) Math.floor(l.getX() + d.getX()) - sx / 2;
                iz = (int) Math.floor(l.getZ() + d.getZ()) - sz / 2;
                iy = l.getBlockY();
            }
        } else {
            throw new IllegalArgumentException("コンソールからは座標とワールドを指定してください: create <名前> [ブロック] <x> <y> <z> <ワールド>");
        }
        BoxRuntime b = plugin.boxes().create(name, w, ix, iy, iz, sx, sy, sz, material);
        ok(s, "箱 '" + name + "' を作成しました (" + sx + "x" + sy + "x" + sz + " / " + ix + "," + iy + "," + iz + " / " + w.getName() + ")。");
        info(s, "モデルの割り当て: /glbbox model " + name + " sample_cube.glb");
    }

    private static boolean isInt(String x) {
        try {
            Integer.parseInt(x);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private void remove(CommandSender s, BoxRuntime b) {
        plugin.boxes().remove(b);
        ok(s, "箱 '" + b.data.name + "' を削除しました。");
    }

    private void list(CommandSender s) {
        if (plugin.boxes().all().isEmpty()) {
            info(s, "箱はまだありません。/glbbox create <名前>");
            return;
        }
        head(s, "箱一覧 (" + plugin.boxes().all().size() + ")");
        for (BoxRuntime b : plugin.boxes().all()) {
            BoxData d = b.data;
            info(s, " - " + d.name + "  [" + d.worldName + " " + d.ix + "," + d.iy + "," + d.iz + "]  model="
                    + (d.model == null ? "-" : d.model) + "  viewers=" + b.viewerCount());
        }
    }

    private void models(CommandSender s) {
        List<String> m = plugin.models().list();
        head(s, "models/ のGLB (" + m.size() + ") — " + plugin.models().dir());
        for (String f : m) info(s, " - " + f);
        if (m.isEmpty()) info(s, "GLBファイルを plugins/GLBBox/models/ に置いてください。");
    }

    private void predict(CommandSender s, String[] a) {
        boolean tapMode = a.length >= 3 && a[1].equalsIgnoreCase("tap");
        int vi = tapMode ? 2 : 1;
        if (a.length > vi) {
            double v = Double.parseDouble(a[vi]);
            if (v < -1 || v > 5) throw new IllegalArgumentException("-1〜5 の範囲で指定してください");
            if (tapMode) plugin.cfg().tapOffsetTicks = v; else plugin.cfg().predictionTicks = v;
            ok(s, (tapMode ? "パケット到着時刻方式の補正 = " : "tick方式の先読み = ") + v + " tick (再読込まで有効。保存は config.yml の render.prediction)");
        } else {
            info(s, "tick方式の先読み = " + plugin.cfg().predictionTicks + " / パケット到着時刻方式の補正 = " + plugin.cfg().tapOffsetTicks
                    + " tick, ping補正=" + plugin.cfg().pingCompensation + " / 到着時刻タップ: " + (plugin.taps() != null ? "有効(" + plugin.taps().count() + "人)" : "無効"));
        }
    }

    private void reload(CommandSender s) {
        plugin.loadSettings();
        plugin.models().invalidateAll();
        for (BoxRuntime b : plugin.boxes().all()) {
            if (b.data.model != null) b.loadModel(b.data.model, e -> {
                if (e != null) err(s, "[" + b.data.name + "] " + e);
            });
            b.markDirty();
        }
        ok(s, "設定とモデルを再読み込みしました。");
    }

    private void infoCmd(CommandSender s, BoxRuntime b) {
        head(s, "箱 '" + b.data.name + "'");
        for (String l : b.describe()) info(s, " " + l);
        World w = b.world();
        if (w != null) {
            int frames = dev.glbbox.box.BoxBuilder.findFrames(w, b.data).size();
            int want = b.data.mapCount();
            s.sendMessage(Component.text(" frames=" + frames + "/" + want + (frames == want ? "" : "  (不足: /glbbox refresh <名前> で再生成)"),
                    frames == want ? NamedTextColor.GREEN : NamedTextColor.RED));
        }
    }

    private void model(CommandSender s, BoxRuntime b, String[] a) {
        if (a.length < 3) {
            err(s, "使い方: /glbbox model <名前> <ファイル|none>");
            return;
        }
        if (a[2].equalsIgnoreCase("none")) {
            b.clearModel();
            plugin.boxes().requestSave();
            ok(s, "モデルを外しました。");
            return;
        }
        String file = String.join(" ", Arrays.copyOfRange(a, 2, a.length));
        info(s, "読み込み中: " + file + " ...");
        b.loadModel(file, e -> {
            if (e != null) {
                err(s, "読み込み失敗: " + e);
                return;
            }
            GlbModel m = b.model();
            plugin.boxes().requestSave();
            ok(s, "'" + file + "' を割り当てました (三角形 " + m.triCount + ", 頂点 " + m.vertexCount + ", アニメ "
                    + m.anims.length + "個)");
            for (String w : m.warnings) err(s, "警告: " + w);
        });
    }

    private void anim(CommandSender s, BoxRuntime b, String[] a) {
        if (a.length < 3) {
            err(s, "使い方: /glbbox anim <名前> list|set|play|pause|stop|speed|loop|time");
            return;
        }
        GlbModel m = b.model();
        String op = a[2].toLowerCase(Locale.ROOT);
        switch (op) {
            case "list" -> {
                if (m == null) { err(s, "モデルが未割り当てです"); return; }
                head(s, "アニメーション (" + m.anims.length + ")");
                for (int i = 0; i < m.anims.length; i++) {
                    info(s, " " + i + ": " + m.anims[i].name + "  " + String.format("%.2fs", m.anims[i].duration));
                }
            }
            case "set" -> {
                if (a.length < 4) { err(s, "アニメ名・番号・none を指定してください"); return; }
                String n = String.join(" ", Arrays.copyOfRange(a, 3, a.length));
                if (m != null && !n.equalsIgnoreCase("none") && m.findAnim(n) < 0) {
                    err(s, "アニメが見つかりません: " + n + " (/glbbox anim " + b.data.name + " list)");
                    return;
                }
                b.data.anim = n.equalsIgnoreCase("none") ? "none" : (m != null ? m.anims[m.findAnim(n)].name : n);
                b.data.baseTime = 0;
                b.rebuild();
                ok(s, "アニメーション: " + b.data.anim);
            }
            case "play" -> { b.setPlaying(true); ok(s, "再生"); }
            case "pause" -> { b.setPlaying(false); ok(s, "一時停止"); }
            case "stop" -> { b.setPlaying(false); b.seek(0); ok(s, "停止 (先頭に戻しました)"); }
            case "speed" -> {
                double v = Double.parseDouble(need(a, 3));
                if (v < -16 || v > 16) throw new IllegalArgumentException("速度は -16〜16");
                b.setSpeed(v);
                ok(s, "速度 x" + v);
            }
            case "loop" -> { b.setLoop(Boolean.parseBoolean(need(a, 3))); ok(s, "ループ: " + b.data.loop); }
            case "time" -> { b.seek(Double.parseDouble(need(a, 3))); ok(s, "時間を移動しました"); }
            default -> err(s, "不明な操作です: " + op);
        }
        plugin.boxes().requestSave();
    }

    private static String need(String[] a, int i) {
        if (a.length <= i) throw new IllegalArgumentException("引数が足りません");
        return a[i];
    }

    private void fit(CommandSender s, BoxRuntime b, String[] a) {
        String mode = need(a, 2).toLowerCase(Locale.ROOT);
        if (!List.of("anim", "static", "none").contains(mode)) throw new IllegalArgumentException("anim | static | none");
        b.data.fit = mode;
        if (a.length > 3) {
            if (a[3].equalsIgnoreCase("auto")) {
                b.data.fitSize = -1;
            } else {
                double v = Double.parseDouble(a[3]);
                int max = Math.max(b.data.sx, Math.max(b.data.sy, b.data.sz));
                if (v < 0.2 || v > max) throw new IllegalArgumentException("サイズは 0.2〜" + max + " (またはauto)");
                b.data.fitSize = v;
            }
        }
        b.rebuild();
        plugin.boxes().requestSave();
        ok(s, "フィット: " + mode + " / サイズ " + (b.data.fitSize > 0 ? String.valueOf(b.data.fitSize) : "auto(箱いっぱい)"));
    }

    private void transform(CommandSender s, BoxRuntime b, String[] a) {
        String op = need(a, 2).toLowerCase(Locale.ROOT);
        BoxData d = b.data;
        switch (op) {
            case "scale" -> {
                d.scale = Double.parseDouble(need(a, 3));
                if (d.scale <= 0 || d.scale > 20) throw new IllegalArgumentException("scale は 0より大きく20以下");
            }
            case "offset" -> {
                d.offX = Double.parseDouble(need(a, 3));
                d.offY = Double.parseDouble(need(a, 4));
                d.offZ = Double.parseDouble(need(a, 5));
            }
            case "rotate" -> {
                d.yaw = Double.parseDouble(need(a, 3));
                d.pitch = a.length > 4 ? Double.parseDouble(a[4]) : 0;
                d.roll = a.length > 5 ? Double.parseDouble(a[5]) : 0;
            }
            case "align" -> {
                String v = need(a, 3).toLowerCase(Locale.ROOT);
                if (!v.equals("center") && !v.equals("ground")) throw new IllegalArgumentException("center | ground");
                d.align = v;
            }
            case "reset" -> {
                d.scale = 1; d.offX = d.offY = d.offZ = 0; d.yaw = d.pitch = d.roll = 0; d.align = "center";
            }
            default -> throw new IllegalArgumentException("scale | offset | rotate | align | reset");
        }
        b.rebuild();
        plugin.boxes().requestSave();
        ok(s, "変換を更新しました (scale=" + d.scale + " offset=" + d.offX + "," + d.offY + "," + d.offZ
                + " rotate=" + d.yaw + "," + d.pitch + "," + d.roll + " align=" + d.align + ")");
    }

    private void quality(CommandSender s, BoxRuntime b, String[] a) {
        String op = need(a, 2).toLowerCase(Locale.ROOT);
        BoxData d = b.data;
        switch (op) {
            case "ss" -> {
                int v = Integer.parseInt(need(a, 3));
                if (v < 0 || v > 4) throw new IllegalArgumentException("ss は 1〜4 (0=設定に従う)");
                d.ss = v;
            }
            case "dither" -> {
                double v = Double.parseDouble(need(a, 3));
                if (v < 0 || v > 2) throw new IllegalArgumentException("dither は 0〜2");
                d.dither = v;
            }
            case "fps" -> {
                int v = Integer.parseInt(need(a, 3));
                if (v < 0 || v > 60) throw new IllegalArgumentException("fps は 1〜60 (0=設定に従う)");
                d.fps = v;
            }
            case "background" -> {
                String v = need(a, 3);
                if (v.equalsIgnoreCase("none")) d.background = -1;
                else d.background = Integer.parseInt(v.startsWith("#") ? v.substring(1) : v, 16) & 0xFFFFFF;
            }
            case "reset" -> { d.ss = 0; d.dither = 1.0; d.fps = 0; d.background = -1; }
            default -> throw new IllegalArgumentException("ss | dither | fps | background | reset");
        }
        b.markDirty();
        plugin.boxes().requestSave();
        ok(s, "品質設定を更新しました (ss=" + d.ss + " dither=" + d.dither + " fps=" + d.fps + " background="
                + (d.background < 0 ? "透明" : String.format("#%06X", d.background)) + ")");
    }

    private void debug(CommandSender s, BoxRuntime b, String[] a) {
        boolean on = a.length > 2 ? a[2].equalsIgnoreCase("on") : !b.data.debug;
        b.data.debug = on;
        b.clearViewers();
        b.markDirty();
        plugin.boxes().requestSave();
        ok(s, "テストパターン: " + (on ? "ON (各面に N/S/W/E/D/U の文字・タイル番号・上向き矢印・左上の黒い角が正しく見えるか確認)" : "OFF"));
    }

    private void refresh(CommandSender s, BoxRuntime b) {
        int n = plugin.boxes().refreshFrames(b);
        ok(s, "額縁を再生成しました (" + n + "/" + b.data.mapCount() + ")");
    }

    private void snapshot(CommandSender s, BoxRuntime b, String[] a) {
        final double x, y, z;
        if (a.length >= 5) {
            x = Double.parseDouble(a[2]);
            y = Double.parseDouble(a[3]);
            z = Double.parseDouble(a[4]);
        } else if (s instanceof Player p) {
            Location e = p.getEyeLocation();
            x = e.getX();
            y = e.getY();
            z = e.getZ();
        } else {
            x = b.data.ix + b.data.sx / 2.0;
            y = b.data.iy + b.data.sy / 2.0;
            z = b.data.iz - 3.0 - b.data.sy;
        }
        java.io.File dir = new java.io.File(plugin.getDataFolder(), "snapshots");
        plugin.runAsync(() -> {
            try {
                List<java.io.File> files = b.snapshot(x, y, z, dir);
                plugin.runSync(() -> ok(s, files.isEmpty() ? "この視点から見える面がありません（箱の外から指定してください）"
                        : "書き出しました: " + files.stream().map(java.io.File::getName).collect(Collectors.joining(", ")) + " → " + dir));
            } catch (java.io.IOException | RuntimeException e) {
                plugin.runSync(() -> err(s, "失敗: " + e.getMessage()));
            }
        });
    }

    private static int[] parseSize(String t) {
        try {
            String[] p = t.toLowerCase(Locale.ROOT).split("x");
            if (p.length == 1) {
                int n = Integer.parseInt(p[0]);
                return new int[]{n, n, n};
            }
            if (p.length == 3) return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])};
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException("大きさは size:6 または size:幅x高x奥 の形式で指定してください (例: size:6x8x6)");
    }

    private void resize(CommandSender s, BoxRuntime b, String[] a) {
        int sx, sy, sz;
        if (a.length >= 5) {
            sx = Integer.parseInt(a[2]);
            sy = Integer.parseInt(a[3]);
            sz = Integer.parseInt(a[4]);
        } else if (a.length == 3) {
            sx = sy = sz = Integer.parseInt(a[2]);
        } else {
            throw new IllegalArgumentException("使い方: /glbbox resize <名前> <幅> <高さ> <奥行>  (または <N>)");
        }
        int n = plugin.boxes().resize(b, sx, sy, sz);
        ok(s, "箱 '" + b.data.name + "' を " + sx + "x" + sy + "x" + sz + " にしました (額縁 " + n + "/" + b.data.mapCount() + ")。モデルは自動で再フィットされます。");
    }

    private void ground(CommandSender s, BoxRuntime b, String[] a) {
        double off = a.length > 2 ? Double.parseDouble(a[2]) : 0.0;
        b.data.align = "ground";
        b.data.offY = off;
        b.rebuild();
        plugin.boxes().requestSave();
        ok(s, "接地: 足を床に合わせました (補正 " + off + " ブロック)。浮いて見えたら負の値、めり込むなら正の値で微調整: /glbbox ground " + b.data.name + " <補正>");
    }

    private void tp(CommandSender s, BoxRuntime b) {
        if (!(s instanceof Player p)) {
            err(s, "プレイヤーのみ");
            return;
        }
        World w = b.world();
        if (w == null) {
            err(s, "ワールドが読み込まれていません");
            return;
        }
        p.teleport(new Location(w, b.data.ix + b.data.sx / 2.0, b.data.iy, b.data.iz - 2.5 - b.data.sy / 2.0, 0f, 0f));
        ok(s, "箱 '" + b.data.name + "' の前へ移動しました。");
    }

    // ------------------------------------------------------------------ tab completion

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        if (!s.hasPermission("glbbox.admin")) return List.of();
        if (a.length == 1) return filter(SUBS, a[0]);
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (a.length == 2 && NEEDS_BOX.contains(sub)) return filter(plugin.boxes().names(), a[1]);
        if (sub.equals("create") && a.length == 3) return filter(CUBE_MATERIALS, a[2]);
        if (a.length == 3) {
            switch (sub) {
                case "model": {
                    List<String> l = new ArrayList<>(plugin.models().list());
                    l.add("none");
                    return filter(l, a[2]);
                }
                case "anim": return filter(List.of("list", "set", "play", "pause", "stop", "speed", "loop", "time"), a[2]);
                case "fit": return filter(List.of("anim", "static", "none"), a[2]);
                case "transform": return filter(List.of("scale", "offset", "rotate", "align", "reset"), a[2]);
                case "quality": return filter(List.of("ss", "dither", "fps", "background", "reset"), a[2]);
                case "debug": return filter(List.of("on", "off"), a[2]);
                default: return List.of();
            }
        }
        if (a.length == 4) {
            String op = a[2].toLowerCase(Locale.ROOT);
            if (sub.equals("anim")) {
                BoxRuntime b = plugin.boxes().get(a[1]);
                if (op.equals("set") && b != null && b.model() != null) {
                    List<String> l = Arrays.stream(b.model().anims).map(x -> x.name).collect(Collectors.toCollection(ArrayList::new));
                    l.add("none");
                    return filter(l, a[3]);
                }
                if (op.equals("loop")) return filter(List.of("true", "false"), a[3]);
            }
            if (sub.equals("transform") && op.equals("align")) return filter(List.of("center", "ground"), a[3]);
            if (sub.equals("quality") && op.equals("background")) return filter(List.of("none", "#000000", "#101018"), a[3]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> src, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return src.stream().filter(x -> x.toLowerCase(Locale.ROOT).startsWith(p)).collect(Collectors.toList());
    }
}
