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
            "fit", "transform", "quality", "debug", "refresh", "tp", "reload", "stats", "snapshot", "predict", "resize", "ground", "density", "dynamic", "render", "opt", "profile", "frametest", "ctltest");
    private static final List<String> NEEDS_BOX = List.of("remove", "info", "model", "anim", "fit", "transform", "quality",
            "debug", "refresh", "tp", "stats", "snapshot", "resize", "ground", "density", "dynamic");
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
                "/glbbox create <名前> [ブロック|air] [size:幅x高x奥|size:N] [x4|x9|x16|x25|lv:N] [x y z [ワールド]]  箱と額縁を作成(既定3x3x3、上限なし、x4/x9/x16/x25=アップスケール、視線の先に設置)",
                "/glbbox create <名前> [ブロック|air] dynamic x9 x36 [dist:ブロック] [size:N]   近づくと x36、離れると x9 に、プレイヤーごとに自動で切り替える箱を作成(2 つの画質は、割り切れる組み合わせ)",
                "/glbbox dynamic <名前> [x9|off|dist <ブロック>|dist auto]   既存の箱の dynamic を、設定 / 解除。dist は、遠くの画質に切り替える距離(箱の表面から)",
                "/glbbox resize <名前> <幅> <高さ> <奥行>   箱の大きさを後から変更 (1つだけ指定すると立方体)",
                "/glbbox density <名前> [x4|x9|x16|x25] 画質レベルを表示/変更 (1=標準、2=x4: 1ブロックを 2x2 枚、3=x16: 4x4 枚、5=x9: 3x3 枚、6=x25: 5x5 枚。要リソースパック glbbox_mapctl)",
                "/glbbox ground <名前> [補正]            足を床に接地 (補正: +で浮かす / -で沈める、ブロック単位)",
                "/glbbox model <名前> <ファイル|none>   plugins/GLBBox/models/ のGLBを割り当て",
                "/glbbox models                         利用可能なGLB一覧",
                "/glbbox anim <名前> list|set <名前|none>|play|pause|stop|speed <x>|loop <true|false>|time <秒>",
                "/glbbox fit <名前> <anim|static|none> [サイズ|auto]   収め方とモデルの大きさ(ブロック数。autoは1ポーズが箱いっぱいになる大きさ)",
                "/glbbox transform <名前> scale <x> | offset <x y z> | rotate <yaw pitch roll> | align <center|ground> | reset",
                "/glbbox quality <名前> ss <1-4> | dither <0-2> | fps <1-240> | background <#RRGGBB|none> | mindist <ブロック|off> | reset",
                "/glbbox debug <名前> [on|off]          向き確認用のテストパターン",
                "/glbbox render [cpu|gpu|status]        描画をCPU/GPU(OpenCL)で切り替え。引数なし/status で現在の状態 (config: render.backend)",
                "/glbbox opt [status|hide on|off|margin n|preshow x|toggles n|tiles n|reset]  大きいアップスケール向けの軽量化を、1つずつ切り替える",
                "/glbbox profile [秒数|stop]            何が詰まっているかを計測(既定15秒、動き回りながら)。結果はサーバーのログ(latest.log)に出る",
                "/glbbox predict [ticks]              視点先読みの量を一時変更(動いたときのずれ調整。config: render.prediction.ticks)",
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
                case "render" -> render(s, a);
                case "opt" -> opt(s, a);
                case "unlock" -> unlock(s, a);
                case "profile" -> profile(s, a);
                case "frametest" -> frameTest(s, a);
                case "ctltest" -> ctlTest(s, a);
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
                        case "density" -> density(s, b, a);
                        case "dynamic" -> dynamic(s, b, a);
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
        int level = 1;
        boolean dynamic = false;
        double dynDist = 0;
        List<Integer> levels = new ArrayList<>();
        int pos = 2;
        while (a.length > pos && !isInt(a[pos])) {
            String t = a[pos++];
            String tl = t.toLowerCase(Locale.ROOT);
            if (tl.startsWith("size:")) {
                int[] dims = parseSize(t.substring(5));
                sx = dims[0]; sy = dims[1]; sz = dims[2];
            } else if (tl.equals("dynamic") || tl.equals("dyn")) {
                dynamic = true;
            } else if (tl.startsWith("dist:") || tl.startsWith("distance:")) {
                dynDist = Double.parseDouble(t.substring(t.indexOf(':') + 1));
                if (dynDist <= 0) throw new IllegalArgumentException("dist: は 0 より大きい値(ブロック)にしてください");
            } else if (levelToken(tl) > 0) {
                level = levelToken(tl);
                levels.add(level);
            } else {
                material = t;
            }
        }
        int dynMin = 0;
        if (dynDist > 0 && !dynamic) throw new IllegalArgumentException("dist: は dynamic と一緒に使います。例: dynamic x9 x36 dist:5");
        if (dynamic) {
            if (levels.size() != 2) throw new IllegalArgumentException("dynamic には、画質を 2 つ指定してください。例: /glbbox create <名前> dynamic x9 x36");
            int k1 = plugin.boxes().densityForLevel(levels.get(0)), k2 = plugin.boxes().densityForLevel(levels.get(1));
            dynMin = Math.min(k1, k2);
            level = plugin.cfg().levelOf(Math.max(k1, k2));
            dev.glbbox.box.BoxManager.checkDynamic(Math.max(k1, k2), dynMin);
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
        BoxRuntime b = plugin.boxes().create(name, w, ix, iy, iz, sx, sy, sz, material, level, dynMin);
        ok(s, "箱 '" + name + "' を作成しました (" + sx + "x" + sy + "x" + sz + " / lv" + level + (dynMin > 0 ? " / dynamic x" + dynMin * dynMin + "〜x" + b.data.density * b.data.density : "") + " / " + ix + "," + iy + "," + iz + " / " + w.getName() + ")。");
        if (dynMin > 0) {
            if (dynDist > 0) plugin.boxes().setDynamicDistance(b, dynDist);
            info(s, "dynamic: 近づくと x" + b.data.density * b.data.density + "、離れると x" + dynMin * dynMin + " まで、プレイヤーごとに自動で切り替えます。箱の表面から " + String.format("%.1f", b.dynamicDistance()) + " ブロック以上で、x" + dynMin * dynMin + " になります(変更: /glbbox dynamic " + name + " dist <ブロック>)。");
            if (!plugin.cfg().hideEmptyFrames) err(s, "注意: render.hide-empty-frames が OFF のため、dynamic は働きません。/glbbox opt hide on で有効にしてください。");
        }
        info(s, "モデルの割り当て: /glbbox model " + name + " sample_cube.glb");
    }

    private static final String[] LEVEL_TOKENS = {null, null, "x4", "x16", "x36", "x9", "x25", "x49", "x64", "x81", "x100", "x121", "x144",
            "x169", "x196", "x225", "x256", "x289", "x324", "x361", "x400", "x441"};

    /** The quality level a command word stands for (x9, x36, hyper, lv:N ...), or 0 if it is not one. */
    private static int levelToken(String tl) {
        if (tl.equals("hyper")) return 4;
        for (int i = 2; i < LEVEL_TOKENS.length; i++) if (LEVEL_TOKENS[i].equals(tl)) return i;
        if (tl.startsWith("lv:") || tl.startsWith("density:")) return Integer.parseInt(tl.substring(tl.indexOf(':') + 1));
        return 0;
    }

    /** /glbbox dynamic <box> [x9|off]: the box looks like its own quality up close and like the given one from afar. */
    private void dynamic(CommandSender s, BoxRuntime b, String[] a) {
        BoxData d = b.data;
        if (a.length < 3) {
            info(s, b.dynamicActive()
                    ? "dynamic: ON  近く x" + d.density * d.density + " 〜 遠く x" + d.dynamicMin * d.dynamicMin + "  箱の表面から " + String.format("%.1f", b.dynamicDistance()) + " ブロック以上で遠くの画質"
                    + (d.dynamicDist > 0 ? "" : "(設定なし: opt lodstep から計算。dist <ブロック> で指定)")
                    : "dynamic: OFF  (使い方: /glbbox dynamic " + d.name + " <遠くの画質 例 x9>|off。近くの画質は、いまの x" + d.density * d.density + ")");
            return;
        }
        String arg = a[2].toLowerCase(Locale.ROOT);
        if (arg.equals("dist") || arg.equals("distance")) {
            if (a.length < 4) {
                info(s, "使い方: /glbbox dynamic " + d.name + " dist <ブロック>|auto(auto = opt lodstep から計算)");
                return;
            }
            double blocks = a[3].equalsIgnoreCase("auto") ? 0 : Double.parseDouble(a[3]);
            if (blocks < 0 || a[3].equalsIgnoreCase("0")) blocks = 0;
            plugin.boxes().setDynamicDistance(b, blocks);
            if (!b.dynamicActive()) info(s, "この箱は、まだ dynamic ではありません。/glbbox dynamic " + d.name + " x9 で設定してください(距離は保存しました)。");
            else ok(s, "箱 '" + d.name + "': 箱の表面から " + String.format("%.1f", b.dynamicDistance()) + " ブロック以上で、遠くの画質 x" + d.dynamicMin * d.dynamicMin + " にします。");
            return;
        }
        if (arg.equals("off")) {
            plugin.boxes().setDynamic(b, 0);
            ok(s, "箱 '" + d.name + "' の dynamic を切りました。");
            return;
        }
        int lv = levelToken(arg);
        if (lv < 1) throw new IllegalArgumentException("画質は x9 のように指定してください(off で切る)");
        int far = plugin.cfg().densityOf(lv);
        plugin.boxes().setDynamic(b, far);
        ok(s, "箱 '" + d.name + "' を dynamic にしました: 近く x" + d.density * d.density + " 〜 遠く x" + far * far + "。");
        if (!plugin.cfg().hideEmptyFrames) err(s, "注意: render.hide-empty-frames が OFF のため、dynamic は働きません。/glbbox opt hide on で有効にしてください。");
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
                if (v < 0 || v > 240) throw new IllegalArgumentException("fps は 1〜240 (0=設定に従う)");
                d.fps = v;
            }
            case "background" -> {
                String v = need(a, 3);
                if (v.equalsIgnoreCase("none")) d.background = -1;
                else d.background = Integer.parseInt(v.startsWith("#") ? v.substring(1) : v, 16) & 0xFFFFFF;
            }
            case "mindist" -> {
                // debug: a window shrinks the picture towards the eye as it gets close; render for a virtual eye that
                // stays at least this far from the face plane so the picture stops shrinking (perspective is then off)
                String v = need(a, 3);
                if (v.equalsIgnoreCase("off")) d.minEyeDist = 0;
                else {
                    double m = Double.parseDouble(v);
                    if (m < 0 || m > 64) throw new IllegalArgumentException("mindist は 0〜64 ブロック (off / 0 = 無効)");
                    d.minEyeDist = m;
                }
            }
            case "reset" -> { d.ss = 0; d.dither = 1.0; d.fps = 0; d.background = -1; d.minEyeDist = 0; }
            default -> throw new IllegalArgumentException("ss | dither | fps | background | mindist | reset");
        }
        b.markDirty();
        plugin.boxes().requestSave();
        ok(s, "品質設定を更新しました (ss=" + d.ss + " dither=" + d.dither + " fps=" + d.fps + " background="
                + (d.background < 0 ? "透明" : String.format("#%06X", d.background))
                + " mindist=" + (d.minEyeDist > 0 ? d.minEyeDist + " ブロック" : "off") + ")");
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

    /** /glbbox render [cpu|gpu|status]: switches the tile renderer for every box (until restart / config reload says otherwise). */
    /** The optimisations added for the big upscale modes, each switchable at runtime (saved to config.yml). */
    private void opt(CommandSender s, String[] a) {
        var c = plugin.cfg();
        String mode = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
        try {
            switch (mode) {
                case "hide" -> {
                    boolean on = a.length > 2 && (a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true"));
                    c.hideEmptyFrames = on;
                    saveOpt("render.hide-empty-frames", on);
                    ok(s, "絵のない額縁を隠す: " + (on ? "ON" : "OFF(隠していた額縁は、すぐ元に戻ります)"));
                }
                case "margin" -> {
                    c.hideMargin = Math.max(0, Math.min(8, Integer.parseInt(a[2])));
                    saveOpt("render.hide-empty-margin", c.hideMargin);
                    ok(s, "絵のあるタイルの周りで額縁を残す範囲: " + c.hideMargin + " タイル");
                }
                case "preshow" -> {
                    c.hidePreshow = a[2].equalsIgnoreCase("off") ? -1 : Math.max(0, Math.min(32, Double.parseDouble(a[2])));
                    saveOpt("render.hide-preshow-distance", c.hidePreshow);
                    ok(s, "回り込む面の額縁を先に見せる: " + (c.hidePreshow < 0 ? "OFF" : c.hidePreshow + " ブロック"));
                }
                case "toggles" -> {
                    c.toggleBudget = Math.max(20, Math.min(4000, Integer.parseInt(a[2])));
                    saveOpt("render.frame-toggles-per-tick", c.toggleBudget);
                    ok(s, "1 tick に表示する額縁の上限: " + c.toggleBudget + "(隠すのは半分)");
                }
                case "tiles" -> {
                    c.tileBudget = a[2].equalsIgnoreCase("off") ? 0 : Math.max(0, Integer.parseInt(a[2]));
                    saveOpt("render.client-tile-budget", c.tileBudget);
                    ok(s, "地図更新の上限: " + (c.tileBudget > 0 ? c.tileBudget + " 枚/秒" : "なし"));
                }
                case "lod" -> {
                    boolean on = a.length > 2 && (a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true"));
                    c.lodEnabled = on;
                    saveOpt("render.lod", on);
                    ok(s, "離れたら粗い地図にまとめる(LOD): " + (on ? "ON(絵を隠す設定 hide が ON のときだけ働きます)" : "OFF"));
                }
                case "lodstep" -> {
                    c.lodStep = Math.max(0.3, Double.parseDouble(a[2]));
                    saveOpt("render.lod-step", c.lodStep);
                    ok(s, "LOD の段の距離: " + c.lodStep + " ブロックごとに、1段まとめる(箱の表面からの距離 ÷ この値 以下の、最大の約数)");
                }
                case "bundle" -> {
                    boolean on = a.length > 2 && a[2].equalsIgnoreCase("on");
                    var fsb = plugin.fastSender();
                    if (on && (fsb == null || !fsb.bundleAvailable())) { err(s, "このサーバーでは、バンドルパケットを使えません"); return; }
                    c.bundleUpdates = on;
                    saveOpt("render.bundle-updates", on);
                    ok(s, "1回の更新ぶんの地図を、まとめて適用させる(タイルごとの更新の遅れ・欠けを防ぐ): " + (on ? "ON" : "OFF"));
                }
                case "inflight" -> {
                    int kb = a[2].equalsIgnoreCase("off") ? 0 : Math.max(0, Integer.parseInt(a[2]));
                    c.maxInflightKb = kb;
                    saveOpt("render.max-inflight-kb", kb);
                    ok(s, "送信待ちの地図データの上限: " + (kb <= 0 ? "OFF" : kb + " KB(これを超えたら、流れるまで更新を止める。キープアライブ切断の予防)"));
                }
                case "lag" -> {
                    double ms = a[2].equalsIgnoreCase("off") ? 0.0 : Math.max(0.0, Double.parseDouble(a[2]));
                    var fsl = plugin.fastSender();
                    if (ms > 0 && (fsl == null || !fsl.pingAvailable() || plugin.taps() == null)) { err(s, "このサーバーでは、クライアントの遅れを測れません"); return; }
                    c.clientLagLimit = ms;
                    saveOpt("render.client-lag-limit", ms);
                    ok(s, "クライアントの遅れの上限: " + (ms <= 0 ? "OFF" : ms + " ms(これを超えたら、追いつくまで更新を止める)"));
                }
                case "edge" -> {
                    c.parallaxEdge = a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true");
                    saveOpt("render.parallax-edge", c.parallaxEdge);
                    ok(s, "角や境目での、視差補正の弱め(隣の面が見える方向のずれを減らして、継ぎ目の隙間を防ぐ): " + (c.parallaxEdge ? "ON" : "OFF(隙間が開くことがある)"));
                }
                case "edgemin" -> {
                    c.parallaxEdgeMin = Math.max(0.0, Math.min(1.0, Double.parseDouble(a[2])));
                    saveOpt("render.parallax-edge-min", c.parallaxEdgeMin);
                    ok(s, "角や境目で、弱めたあとに残す補正の割合: " + c.parallaxEdgeMin + "(0 = 完全に切る、1 = 弱めない)");
                }
                case "edgefade" -> {
                    c.parallaxEdgeFade = Math.max(0.05, Math.min(5.0, Double.parseDouble(a[2])));
                    saveOpt("render.parallax-edge-fade", c.parallaxEdgeFade);
                    ok(s, "箱の外へ、何ブロック出たら、残す割合まで弱めるか: " + c.parallaxEdgeFade + " ブロック");
                }
                case "edgemotion" -> {
                    c.parallaxEdgeMotion = a[2].equalsIgnoreCase("off") ? 0.0 : Math.max(0.0, Math.min(1.0, Double.parseDouble(a[2])));
                    saveOpt("render.parallax-edge-motion", c.parallaxEdgeMotion);
                    ok(s, "角から近づく / 遠ざかる動きのときだけ、視差補正を弱める: " + (c.parallaxEdgeMotion <= 0 ? "OFF(動きに関係なく、いつも弱める)" : "動きのうち、角に向かう / 離れる成分が " + c.parallaxEdgeMotion + " 以上で、全開"));
                }
                case "tight" -> {
                    c.hideTight = a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true");
                    saveOpt("render.hide-tight", c.hideTight);
                    ok(s, "正面側の面でも、空の地図の額縁を隠す(近づいても、preshow で全部残さない): " + (c.hideTight ? "ON" : "OFF(従来どおり。面の平面の手前 " + c.hidePreshow + " ブロック以内は、全部残す)"));
                }
                case "idle" -> {
                    c.hideIdleTicks = Math.max(0, Math.min(600, Integer.parseInt(a[2])));
                    saveOpt("render.hide-empty-idle-ticks", c.hideIdleTicks);
                    ok(s, "空になってから、額縁を隠すまでの待ち: " + c.hideIdleTicks + " tick" + (c.hideIdleTicks == 0 ? "(すぐ隠す)" : ""));
                }
                case "minpx" -> {
                    c.hideMinPixels = Math.max(1, Math.min(16384, Integer.parseInt(a[2])));
                    saveOpt("render.hide-empty-min-pixels", c.hideMinPixels);
                    ok(s, "不透明なピクセルがこれ未満の地図は、空とみなす: " + c.hideMinPixels + (c.hideMinPixels <= 1 ? "(1 つも映っていない地図だけが、空)" : " ピクセル(数点の絵は、消えます)"));
                }
                case "conenarrow" -> {
                    c.coneNarrow = a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true");
                    saveOpt("render.view-cone-narrow", c.coneNarrow);
                    ok(s, "近いときに円錐を絞る機能(切り離し中。conenear / conedist / coneblank が効く): " + (c.coneNarrow ? "ON" : "OFF"));
                }
                case "cone" -> {
                    c.coneDegrees = Math.max(30, Math.min(180, Double.parseDouble(a[2])));
                    saveOpt("render.view-cone-degrees", c.coneDegrees);
                    ok(s, "視野の円錐の半角(離れているとき): " + c.coneDegrees + "°(この外のタイルは描きません)");
                }
                case "conenear" -> {
                    c.coneNearDegrees = a[2].equalsIgnoreCase("off") ? 0.0 : Math.max(0.0, Math.min(180, Double.parseDouble(a[2])));
                    saveOpt("render.view-cone-near-degrees", c.coneNearDegrees);
                    ok(s, "箱に近いときの、円錐の半角: " + (c.coneNearDegrees <= 0 ? "OFF(近くても広いまま。円錐の外のタイルを空にする処理も止まります)"
                            : c.coneNearDegrees + "°(画面の端が欠けるなら 75〜85 に上げる)"));
                }
                case "conedist" -> {
                    c.coneNearDistance = Math.max(0.0, Math.min(32.0, Double.parseDouble(a[2])));
                    saveOpt("render.view-cone-near-distance", c.coneNearDistance);
                    ok(s, "箱から何ブロック以内で、近いときの円錐を使うか: " + c.coneNearDistance + " ブロック(その 2 倍の距離で、広い方へ戻る)");
                }
                case "coneblank" -> {
                    c.coneBlankJobs = a[2].equalsIgnoreCase("off") ? 0 : Math.max(0, Math.min(200, Integer.parseInt(a[2])));
                    saveOpt("render.view-cone-blank-jobs", c.coneBlankJobs);
                    ok(s, "円錐の外に何回続けて出たら、タイルを空にして額縁を隠すか: " + (c.coneBlankJobs <= 0 ? "OFF(絵を残す)" : c.coneBlankJobs + " 回")
                            + "  ※ 近いときの円錐(conenear)が ON のときだけ働きます");
                }
                case "lodtrace" -> {
                    c.lodTrace = a[2].equalsIgnoreCase("on");
                    ok(s, "切り替えの記録(サーバーのログに [lodtrace] で出る。保存はされない): " + (c.lodTrace ? "ON" : "OFF")
                            + (c.lodTrace ? "  ※ 箱へ近づいて切り替えを起こし、カクついたら、ログの [lodtrace] の行を見せてください" : ""));
                }
                case "focus" -> {
                    String v = a[2].toLowerCase(Locale.ROOT);
                    if (v.equals("refdist")) {
                        if (a.length < 4) { err(s, "使い方: /glbbox opt focus refdist <ブロック|off>(1.5 = 既定。箱本来の細かさ(x4 など)が見える距離。これより近づいても、見た目を保つ。off = この制限なし)"); return; }
                        c.focusRefDistance = a[3].equalsIgnoreCase("off") ? 0.0 : Math.max(0.0, Math.min(32.0, Double.parseDouble(a[3])));
                        saveOpt("render.focus-ref-distance", c.focusRefDistance);
                        ok(s, "focus: 箱本来の細かさの基準距離 " + (c.focusRefDistance <= 0 ? "OFF" : c.focusRefDistance + " ブロック"));
                    } else if (v.equals("detail")) {
                        if (a.length < 4) { err(s, "使い方: /glbbox opt focus detail <倍率|off>(1.3 = 既定。1 = 画面に映る分だけ。0 / off = 距離に関係なく、額縁の許す限り細かく)"); return; }
                        c.focusDetail = a[3].equalsIgnoreCase("off") ? 0.0 : Math.max(0.0, Math.min(4.0, Double.parseDouble(a[3])));
                        saveOpt("render.focus-detail", c.focusDetail);
                        ok(s, "focus: 細かさの目安 " + (c.focusDetail <= 0 ? "OFF(額縁の許す限り細かく)" : "画面に映る分の " + c.focusDetail + " 倍"));
                    } else if (v.equals("max") || v.equals("reach")) {
                        if (a.length < 4) { err(s, "使い方: /glbbox opt focus " + v + " <数>"); return; }
                        int x = Integer.parseInt(a[3]);
                        if (v.equals("max")) { c.focusMaxDensity = Math.max(2, Math.min(31, x)); saveOpt("render.focus-max-density", c.focusMaxDensity); }
                        else { c.focusReach = Math.max(0, Math.min(7, x)); saveOpt("render.focus-reach", c.focusReach); }
                        ok(s, "focus: 最大の細かさ x" + c.focusMaxDensity * c.focusMaxDensity + "(1 ブロックあたり " + c.focusMaxDensity + "x" + c.focusMaxDensity + " 枚)、額縁を離せる距離 " + c.focusReach + " ブロック");
                    } else {
                        boolean on = v.equals("on") || v.equals("true");
                        c.focus = on;
                        saveOpt("render.focus", on);
                        ok(s, "focus(近づいて小さく映る範囲だけ、余った額縁で細かくする): " + (on ? "ON" : "OFF")
                                + (on ? "  ※ アップスケールの箱で、dynamic でないものだけに働きます。リソースパックの更新が必要です。状態は /glbbox stats で見られます" : ""));
                    }
                }
                case "lodspread" -> {
                    c.lodSpreadMaps = a[2].equalsIgnoreCase("off") ? 0 : Math.max(0, Math.min(5000, Integer.parseInt(a[2])));
                    saveOpt("render.lod-switch-spread-maps", c.lodSpreadMaps);
                    ok(s, "画質が細かくなる切り替えを、分けて行う(1 回の更新あたりの地図の数): " + (c.lodSpreadMaps <= 0 ? "OFF(一度に全部切り替える)" : c.lodSpreadMaps + " 枚ぶん")
                            + "  ※ 切り替えの一瞬のカクつきが残るなら、小さくする(48 など)。絵の切り替わりが遅く見えるなら、大きくする");
                }
                case "parallax" -> {
                    c.parallax = a[2].equalsIgnoreCase("off") ? 0.0 : a[2].equalsIgnoreCase("on") ? 1.0 : Math.max(0.0, Math.min(3.0, Double.parseDouble(a[2])));
                    saveOpt("render.parallax", c.parallax);
                    ok(s, "視点ずれの補正(クライアントのシェーダーが、地図を実際のカメラへ寄せる): " + (c.parallax <= 0 ? "OFF" : "ON(奥行きの係数 " + c.parallax + ")")
                            + "  ※ リソースパックの更新が必要。次の更新から効きます");
                }
                case "hidemode" -> {
                    boolean item = a.length > 2 && a[2].equalsIgnoreCase("item");
                    var fsn = plugin.fastSender();
                    if (item && (fsn == null || !fsn.frameItemsAvailable())) {
                        err(s, "この環境では、空アイテム方式を使えません(entity 方式のままです)。");
                        return;
                    }
                    c.hideByItem = item;
                    saveOpt("render.hide-mode", item ? "item" : "entity");
                    ok(s, "額縁の隠し方: " + (item ? "item(空のアイテムを送る。額縁は消さず、再表示でスポーンしない)" : "entity(額縁そのものを消す)"));
                }
                case "minchange" -> {
                    c.minChange = Math.max(0, Integer.parseInt(a[2]));
                    saveOpt("render.min-changed-pixels", c.minChange);
                    ok(s, "これより少ないピクセルしか変わらないタイルは、まだ送らない: " + (c.minChange > 0 ? c.minChange + " ピクセル未満" : "OFF(変化は全部送る)"));
                }
                case "adapt" -> {
                    boolean on = a.length > 2 && (a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true"));
                    c.adaptiveRate = on;
                    saveOpt("render.adaptive-rate", on);
                    ok(s, "クライアントの遅れに合わせて更新を落とす: " + (on ? "ON" : "OFF"));
                }
                case "gpuduty" -> {
                    c.gpuDuty = a[2].equalsIgnoreCase("off") ? 0 : Math.max(0, Math.min(1, Double.parseDouble(a[2])));
                    saveOpt("render.gpu-duty", c.gpuDuty);
                    ok(s, "GPU 描画が GPU を使う時間の割合の上限: " + (c.gpuDuty > 0 ? (int) Math.round(c.gpuDuty * 100) + "%" : "なし") + "(残りは、ゲームの描画に空けます)");
                }
                case "reset" -> {
                    c.gpuDuty = 0; saveOpt("render.gpu-duty", 0);
                    c.hideTight = true; c.hideIdleTicks = 20; c.hideMinPixels = 1; c.coneNarrow = false;
                    saveOpt("render.hide-tight", true); saveOpt("render.hide-empty-idle-ticks", 20); saveOpt("render.hide-empty-min-pixels", 1); saveOpt("render.view-cone-narrow", false);
                    c.coneDegrees = 105; c.coneNearDegrees = 70; c.coneNearDistance = 1.5; c.coneBlankJobs = 8;
                    c.lodSpreadMaps = 96; saveOpt("render.lod-switch-spread-maps", 96);
                    c.focus = false; saveOpt("render.focus", false); c.focusMaxDensity = 12; saveOpt("render.focus-max-density", 12); c.focusReach = 2; saveOpt("render.focus-reach", 2); c.focusDetail = 1.3; saveOpt("render.focus-detail", 1.3); c.focusRefDistance = 1.5; saveOpt("render.focus-ref-distance", 1.5);
                    saveOpt("render.view-cone-degrees", 105); saveOpt("render.view-cone-near-degrees", 70);
                    saveOpt("render.view-cone-near-distance", 1.5); saveOpt("render.view-cone-blank-jobs", 8);
                    c.adaptiveRate = false; saveOpt("render.adaptive-rate", false);
                    c.minChange = 0; saveOpt("render.min-changed-pixels", 0);
                    c.hideByItem = false; saveOpt("render.hide-mode", "entity");
                    c.lodEnabled = false; saveOpt("render.lod", false);
                    c.lodStep = 1.5; saveOpt("render.lod-step", 1.5);
                    c.hideEmptyFrames = false; c.hideMargin = 3; c.hidePreshow = 0.75; c.toggleBudget = 300; c.tileBudget = 0; c.bundleUpdates = false; c.parallax = 0.0; saveOpt("render.parallax", 0.0); c.parallaxEdge = true; c.parallaxEdgeMin = 0.0; c.parallaxEdgeFade = 0.5; c.parallaxEdgeMotion = 0.0; saveOpt("render.parallax-edge-motion", 0.0); saveOpt("render.parallax-edge", true); saveOpt("render.parallax-edge-min", 0.0); saveOpt("render.parallax-edge-fade", 0.5); c.clientLagLimit = 0.0; c.maxInflightKb = 4096;
                    saveOpt("render.max-inflight-kb", 4096);
                    saveOpt("render.bundle-updates", false);
                    saveOpt("render.client-lag-limit", 0.0);
                    saveOpt("render.hide-empty-frames", false);
                    saveOpt("render.hide-empty-margin", 3);
                    saveOpt("render.hide-preshow-distance", 0.75);
                    saveOpt("render.frame-toggles-per-tick", 300);
                    saveOpt("render.client-tile-budget", 0);
                    ok(s, "軽量化の設定を、すべて OFF / 既定値に戻しました。描画は /glbbox render cpu|gpu で別に切り替えます。");
                }
                case "status" -> {
                    head(s, "軽量化の設定(上から順に、1つずつ ON にして比べる)");
                    info(s, " 描画      : " + (plugin.gpu() != null ? "GPU" : "CPU") + "   (/glbbox render cpu|gpu)");
                    info(s, " hide      : " + (c.hideEmptyFrames ? "ON" : "OFF") + "   絵のない額縁を、見る人から隠す   (/glbbox opt hide on|off)");
                    info(s, " lod       : " + (c.lodEnabled ? "ON  (段の距離 " + c.lodStep + " ブロック)" : "OFF") + "   離れたら、地図を 2x2 / 3x3 …にまとめて、額縁と更新を減らす(hide が ON のときだけ)   (opt lod on|off, opt lodstep <ブロック>)");
                    info(s, " bundle    : " + (c.bundleUpdates ? "ON" : "OFF") + "   1回の更新ぶんの地図を、クライアントが一度に適用する(一部だけ遅れて欠けるのを防ぐ)   (opt bundle on|off)");
                    info(s, " inflight  : " + (c.maxInflightKb <= 0 ? "OFF" : c.maxInflightKb + " KB") + "   送信待ちの地図データがこれを超えたら、流れるまで更新を止める(送りすぎで切断されるのを防ぐ)   (opt inflight <KB|off>)");
                    info(s, " lag       : " + (c.clientLagLimit <= 0 ? "OFF" : c.clientLagLimit + " ms") + "   クライアントがこれ以上遅れたら、追いつくまで更新を止める(遅れてから超高速で追いつくのを防ぐ)   (opt lag <ms|off>)");
                    info(s, " edge      : " + (c.parallaxEdge ? "ON  (残す割合 " + c.parallaxEdgeMin + "、" + c.parallaxEdgeFade + " ブロックで)" : "OFF") + "   角や境目で、隣の面が見える方向の視差補正を弱めて、継ぎ目の隙間を防ぐ   (opt edge on|off, opt edgemin <0-1>, opt edgefade <ブロック>)");
                    info(s, " edgemotion: " + (c.parallaxEdgeMotion <= 0 ? "OFF (いつも弱める)" : c.parallaxEdgeMotion + " (角に向かう / 離れる動きの割合がこれ以上で、全開)") + "   (opt edgemotion <0-1|off>)");
                    info(s, " cone      : " + c.coneDegrees + "°   視野の円錐の半角(離れているとき)。この外のタイルは描かない   (opt cone <30-180>)");
                    info(s, " tight     : " + (c.hideTight ? "ON" : "OFF") + "   正面側の面でも、空の地図の額縁を隠す(近づいても全部は残さない)。余白は margin   (opt tight on|off)");
                    info(s, " idle      : " + c.hideIdleTicks + " tick   空になってから、額縁を隠すまでの待ち   (opt idle <tick>)");
                    info(s, " minpx     : " + c.hideMinPixels + "   不透明なピクセルがこれ未満の地図は、空とみなす(1 = 完全に空のものだけ)   (opt minpx <n>)");
                    info(s, " conenarrow: " + (c.coneNarrow ? "ON" : "OFF(切り離し中)") + "   近いときに円錐を絞って、外のタイルを空にする機能の、本体スイッチ   (opt conenarrow on|off)");
                    info(s, " conenear  : " + (c.coneNearDegrees <= 0 ? "OFF" : c.coneNearDegrees + "°、" + c.coneNearDistance + " ブロック以内") + "   箱に近いときは、円錐を絞って、額縁と描画を減らす(端が欠けるなら上げる)   (opt conenear <度|off>, opt conedist <ブロック>)");
                    info(s, " coneblank : " + (c.coneBlankJobs <= 0 ? "OFF" : c.coneBlankJobs + " 回") + "   円錐の外に続けて出たタイルを空にして、額縁を隠す回数   (opt coneblank <回|off>)");
                    info(s, " focus     : " + (c.focus ? "ON" : "OFF") + "   近づいて小さく映る範囲だけ、余った額縁で細かくする(最大 " + c.focusMaxDensity + "x" + c.focusMaxDensity + " 枚/ブロック、額縁を離せる距離 " + c.focusReach + " ブロック)。dynamic の箱には働かない");
                    info(s, " lodspread : " + (c.lodSpreadMaps <= 0 ? "OFF" : c.lodSpreadMaps + " 枚ぶん") + "   画質が細かくなる切り替えを、何回かに分けて行う(1 回の更新あたり)。切り替えの一瞬のカクつきを抑える   (opt lodspread <枚数|off>)");
                    info(s, " parallax  : " + (c.parallax <= 0 ? "OFF" : "ON  (奥行きの係数 " + c.parallax + ")") + "   更新の間も、地図をクライアントで実際のカメラへ寄せる(追従の揺れを減らす)。パックの更新が必要   (opt parallax on|off|<0-3>)");
                    info(s, " hidemode  : " + (c.hideByItem ? "item" : "entity") + "   額縁の隠し方(item = 空アイテムを送る。再表示が軽い)   (opt hidemode item|entity)");
                    info(s, " margin    : " + c.hideMargin + "   絵のある所の周り何タイルの額縁を残すか   (opt margin <0-8>)");
                    info(s, " preshow   : " + (c.hidePreshow < 0 ? "OFF" : c.hidePreshow + " ブロック") + "   回り込む面の額縁を先に見せる   (opt preshow <ブロック|off>)");
                    info(s, " toggles   : " + c.toggleBudget + "   1 tick に表示する額縁の上限   (opt toggles <n>)");
                    info(s, " minchange : " + (c.minChange > 0 ? c.minChange + " ピクセル未満は送らない" : "OFF") + "   変わりの少ないタイルは、まだ送らない(更新枚数を減らす)   (opt minchange <ピクセル数>)");
                    info(s, " adapt     : " + (c.adaptiveRate ? "ON" : "OFF") + "   クライアントが遅れたら更新を落とす(溜まりを防ぐ)   (opt adapt on|off)");
                    info(s, " gpuduty   : " + (c.gpuDuty > 0 ? Math.round(c.gpuDuty * 100) + "%" : "OFF") + "   GPU描画のとき、GPUを使う時間の割合の上限(ゲームに空ける)   (opt gpuduty <0-1|off>)");
                    info(s, " tiles     : " + (c.tileBudget > 0 ? c.tileBudget + " 枚/秒" : "OFF") + "   地図更新の上限   (opt tiles <枚/秒|off>)");
                    info(s, " 全部戻す  : /glbbox opt reset");
                }
                default -> err(s, "/glbbox opt [status|hide on|off|margin n|preshow x|toggles n|tiles n|reset]");
            }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException ex) {
            err(s, "値が必要です(例: /glbbox opt margin 3)");
        }
    }

    /** /glbbox unlock [on|off]: x36 and above stay hidden and refused until this is run. */
    /** /glbbox profile [seconds|stop]: measures what is the bottleneck; the report goes to the server log. */
    private void profile(CommandSender s, String[] a) {
        var p = plugin.profiler();
        if (a.length >= 2 && a[1].equalsIgnoreCase("stop")) {
            if (!p.active) { info(s, "計測は実行していません"); return; }
            p.finish();
            return;
        }
        int sec = 15;
        if (a.length >= 2) sec = Integer.parseInt(a[1]);
        if (sec < 3 || sec > 300) { err(s, "秒数は 3〜300 で指定してください"); return; }
        String e = p.start(s, sec);
        if (e != null) { err(s, e); return; }
        ok(s, "計測を開始しました(" + sec + "秒)。箱の周りを動き回ってください。結果はサーバーのログ(latest.log)に [profile] で出ます");
    }

    private void unlock(CommandSender s, String[] a) {
        boolean on = a.length < 2 || !a[1].equalsIgnoreCase("off");
        plugin.cfg().extremeUnlocked = on;
        saveOpt("render.unlock-extreme", on);
        if (on) {
            ok(s, "x36 以上のモードをアンロックしました(x36 / x49 / x64 / x81 / x100 / x121 / x144 / x169 / x196 / x225 / x256 / x289 / x324 / x361 / x400 / x441)。");
            info(s, "これらは、ふだんは動作が安定しません(クライアントの FPS の低下、更新の遅れ、切断)。小さな箱(size:1)から試してください。ロックし直すには /glbbox unlock off");
        } else {
            ok(s, "x36 以上のモードをロックしました。すでにそのモードの箱は、そのまま動きます。");
        }
    }

    private void saveOpt(String key, Object v) {
        plugin.getConfig().set(key, v);
        plugin.saveConfig();
    }

    private void render(CommandSender s, String[] a) {
        String mode = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
        switch (mode) {
            case "gpu" -> {
                String why = plugin.setBackend(true);
                if (why != null) {
                    err(s, "GPUを使えませんでした(CPUのままです): " + why);
                    info(s, "OpenCL対応のGPUドライバと、64bitアトミック(cl_khr_int64_extended_atomics)が必要です。");
                    return;
                }
                plugin.saveBackendChoice("gpu");
                ok(s, "GPU描画に切り替えました: " + plugin.gpu().deviceName() + " (次回の起動でも GPU を使います)");
            }
            case "budget" -> {
                if (a.length < 3) {
                    int cur = plugin.cfg().tileBudget;
                    info(s, "クライアントへの地図更新の上限: " + (cur > 0 ? cur + " 枚/秒" : "なし") + "  (/glbbox render budget <枚/秒|off>)");
                    return;
                }
                int n = a[2].equalsIgnoreCase("off") ? 0 : Math.max(0, Integer.parseInt(a[2]));
                plugin.cfg().tileBudget = n;
                plugin.getConfig().set("render.client-tile-budget", n);
                plugin.saveConfig();
                ok(s, n > 0 ? "地図更新を毎秒 " + n + " 枚までにしました(1回の描画で送る枚数に応じて、更新間隔が延びます)。" : "地図更新の上限をなくしました。");
            }
            case "cpu" -> {
                plugin.setBackend(false);
                plugin.saveBackendChoice("cpu");
                ok(s, "CPU描画に切り替えました。");
            }
            case "status" -> {
                var g = plugin.gpu();
                head(s, "描画バックエンド");
                if (g != null) {
                    info(s, " GPU: " + g.deviceName() + " (" + g.deviceMemory() / (1024 * 1024) + " MB) / 直近1回 "
                            + String.format("%.1f", g.lastMs) + " ms / 累計 " + g.frames + " 面・" + g.tiles + " タイル");
                } else {
                    info(s, " CPU (スレッド " + plugin.cfg().threads + ")" + (plugin.gpuNote().isEmpty() ? "" : "  ※GPU不可: " + plugin.gpuNote()));
                }
            }
            default -> err(s, "使い方: /glbbox render [cpu|gpu|status]");
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Experiment for the resource pack glbbox_mapctl: maps whose first 8 pixels are a control block are re-placed by the
    // client's vertex shader. /glbbox ctltest [x y z [world]] puts FOUR frames (facing N, S, W, E) into ONE block cell;
    // each carries "display plane = NORTH, 2x2 grid, cell (i, j)". With the pack on, they must show up as a 2x2 grid of
    // half-size maps 1 2 / 3 4 on the cell's south wall, seen from the north. /glbbox ctltest clear removes everything.
    // ---------------------------------------------------------------------------------------------------------------
    private static final String CTLTEST_OWNER = "ctltest";
    private final List<org.bukkit.map.MapView> ctlViews = new ArrayList<>();

    private org.bukkit.map.MapView ctlMap(World w, int idx, byte[] control) {
        org.bukkit.map.MapView view = Bukkit.createMap(w);
        for (org.bukkit.map.MapRenderer r : new ArrayList<>(view.getRenderers())) view.removeRenderer(r);
        view.setTrackingPosition(false);
        view.setUnlimitedTracking(false);
        view.addRenderer(new org.bukkit.map.MapRenderer(false) {
            private boolean drawn;

            @Override
            public void render(org.bukkit.map.MapView map, org.bukkit.map.MapCanvas canvas, Player viewer) {
                if (drawn) return;
                drawn = true;
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g = img.createGraphics();
                java.awt.Color[] bg = {new java.awt.Color(0xFFB3B3), new java.awt.Color(0xB3FFB3), new java.awt.Color(0xB3B3FF), new java.awt.Color(0xFFFFB3)};
                g.setColor(bg[idx % 4]);
                g.fillRect(0, 0, 128, 128);
                g.setColor(java.awt.Color.WHITE);
                g.fillRect(0, 0, 128, 4); g.fillRect(0, 124, 128, 4); g.fillRect(0, 0, 4, 128); g.fillRect(124, 0, 4, 128);
                g.setColor(java.awt.Color.RED);
                g.fillRect(24, 4, 80, 14);                  // image top
                g.setColor(java.awt.Color.BLUE);
                g.fillRect(110, 24, 14, 80);                // image right
                g.setColor(java.awt.Color.BLACK);
                g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 96));
                g.drawString(String.valueOf(idx + 1), 34, 104);
                g.dispose();
                canvas.drawImage(0, 0, img);
                for (int k = 0; k < control.length; k++) canvas.setPixel(k, 0, control[k]);
            }
        });
        ctlViews.add(view);
        return view;
    }

    private void ctlTest(CommandSender s, String[] a) {
        if (a.length > 1 && a[1].equalsIgnoreCase("clear")) {
            int frames = 0;
            for (World w : Bukkit.getWorlds()) {
                for (org.bukkit.entity.Entity e : new ArrayList<>(w.getEntities())) {
                    String owner = e.getPersistentDataContainer().get(dev.glbbox.box.BoxBuilder.keyBox, org.bukkit.persistence.PersistentDataType.STRING);
                    if (!CTLTEST_OWNER.equals(owner)) continue;
                    if (e instanceof org.bukkit.entity.ItemFrame f) f.setItem(null, false);
                    e.remove();
                    frames++;
                }
            }
            for (org.bukkit.map.MapView v : ctlViews) {
                for (org.bukkit.map.MapRenderer r : new ArrayList<>(v.getRenderers())) v.removeRenderer(r);
            }
            int maps = ctlViews.size();
            ctlViews.clear();
            ok(s, "額縁 " + frames + " 個を削除し、試験用の地図 " + maps + " 枚の描画を外しました。(出す時に置いた一時ブロックは、その場で元に戻しています)");
            return;
        }
        World w;
        int bx, by, bz;
        if (a.length >= 4) {
            bx = Integer.parseInt(a[1]); by = Integer.parseInt(a[2]); bz = Integer.parseInt(a[3]);
            w = a.length > 4 ? Bukkit.getWorld(a[4]) : (s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0));
            if (w == null) throw new IllegalArgumentException("ワールドが見つかりません");
        } else if (s instanceof Player p) {
            Location l = p.getLocation();
            w = p.getWorld();
            bx = l.getBlockX(); by = l.getBlockY(); bz = l.getBlockZ() + 4;
        } else {
            throw new IllegalArgumentException("コンソールからは座標を指定してください: ctltest <x> <y> <z> [ワールド]");
        }
        final Block cell = w.getBlockAt(bx, by, bz);
        final BlockFace[] sides = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST};
        // each frame needs something to hang on while it is created: borrow the four neighbours, put them back afterwards
        final List<Object[]> saved = new ArrayList<>();
        for (BlockFace f : sides) {
            Block nb = cell.getRelative(f);
            saved.add(new Object[]{nb, nb.getBlockData()});
            nb.setType(org.bukkit.Material.BARRIER, false);
        }
        int spawned = 0;
        try {
            for (int idx = 0; idx < 4; idx++) {
                byte[] ctl = dev.glbbox.render.ControlBlock.pixels(0, 2, idx % 2, idx / 2, 0); // display plane NORTH, 2x2 grid, cell (i, j), same cell
                org.bukkit.inventory.ItemStack item = dev.glbbox.box.BoxBuilder.mapItem(ctlMap(w, idx, ctl));
                if (dev.glbbox.box.BoxBuilder.spawnOne(cell, sides[idx], item, CTLTEST_OWNER, idx)) spawned++;
            }
        } finally {
            for (Object[] sv : saved) ((Block) sv[0]).setBlockData((org.bukkit.block.data.BlockData) sv[1], false);
        }
        ok(s, "額縁 " + spawned + "/4 個を、ブロック (" + bx + "," + by + "," + bz + ") に重ねて出しました(向き: 北・南・西・東)。");
        info(s, "リソースパック glbbox_mapctl を有効にして、北側(z が小さい側)から、そのブロックの南の壁を見てください。");
        info(s, " 期待: 半分の大きさの地図が 2×2 で並び、1 2 / 3 4 と読める(赤い帯が上)。消すには /glbbox ctltest clear");
    }

    private static final String FRAMETEST_TAG = "glbbox_frametest";

    /**
     * Diagnostic: can an item frame be moved by a fraction of a block with Paper's Entity#teleport (and spawned at a
     * fractional location), with and without "fixed"? Spawns a grid of glow item frames in front of stone and logs
     * where each ends up right after and two seconds later.  /glbbox frametest [x y z [world]] | clear
     */
    private void frameTest(CommandSender s, String[] a) {
        if (a.length > 1 && a[1].equalsIgnoreCase("clear")) {
            int n = 0;
            for (World w : Bukkit.getWorlds()) {
                for (org.bukkit.entity.Entity e : new ArrayList<>(w.getEntities())) {
                    if (e.getScoreboardTags().contains(FRAMETEST_TAG)) { e.remove(); n++; }
                }
            }
            ok(s, n + " 個を削除しました。(石のブロックは残ります)");
            return;
        }
        World w;
        int bx, by, bz;
        if (a.length >= 4) {
            bx = Integer.parseInt(a[1]); by = Integer.parseInt(a[2]); bz = Integer.parseInt(a[3]);
            w = a.length > 4 ? Bukkit.getWorld(a[4]) : (s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0));
            if (w == null) throw new IllegalArgumentException("ワールドが見つかりません");
        } else if (s instanceof Player p) {
            Location l = p.getLocation();
            w = p.getWorld();
            bx = l.getBlockX() + 2; by = l.getBlockY(); bz = l.getBlockZ() + 3;
        } else {
            throw new IllegalArgumentException("コンソールからは座標を指定してください: frametest <x> <y> <z> [ワールド]");
        }
        final org.bukkit.inventory.ItemStack item = dev.glbbox.box.BoxBuilder.mapItem(Bukkit.createMap(w));
        final String[] cols = {"plain", "teleport x+0.5", "teleport depth 0.5", "teleport depth 0.05", "spawn at x+0.25,depth 0.3"};
        final List<Object[]> rows = new ArrayList<>(); // {label, entity, location right after}
        final org.bukkit.block.BlockFace facing = BlockFace.NORTH; // the frame hangs on the block to its south (z+1)
        for (int row = 0; row < 2; row++) {
            final boolean fixed = row == 1;
            for (int col = 0; col < cols.length; col++) {
                final int cx = bx + col * 2, cy = by + row * 2, cz = bz;
                w.getBlockAt(cx, cy, cz + 1).setType(org.bukkit.Material.STONE, false);
                final Location cell = new Location(w, cx + 0.5, cy + 0.5, cz + 0.5);
                final int c = col;
                Location at = c == 4 ? cell.clone().add(0.25, 0, 0.3 - 0.5) : cell;
                org.bukkit.entity.GlowItemFrame f;
                try {
                    f = w.spawn(at, org.bukkit.entity.GlowItemFrame.class, e -> {
                        e.setFacingDirection(facing, true);
                        e.setFixed(fixed);
                        e.setItem(item, false);
                        e.addScoreboardTag(FRAMETEST_TAG);
                        e.setPersistent(false);
                    });
                } catch (RuntimeException ex) {
                    plugin.getLogger().info("[frametest] fixed=" + fixed + " " + cols[col] + ": spawn failed: " + ex);
                    continue;
                }
                Location afterSpawn = f.getLocation();
                boolean tpOk = true;
                if (c == 1) tpOk = f.teleport(f.getLocation().add(0.5, 0, 0));
                else if (c == 2) tpOk = f.teleport(f.getLocation().add(0, 0, -0.5));
                else if (c == 3) tpOk = f.teleport(f.getLocation().add(0, 0, -0.05));
                rows.add(new Object[]{"fixed=" + fixed + " | " + cols[col], f, afterSpawn.clone(), f.getLocation().clone(), tpOk});
            }
        }
        final CommandSender who = s;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            List<String> out = new ArrayList<>();
            for (Object[] r : rows) {
                org.bukkit.entity.Entity e = (org.bukkit.entity.Entity) r[1];
                Location sp = (Location) r[2], tp = (Location) r[3];
                out.add(String.format("%-34s spawn(%.4f, %.4f, %.4f) -> after tp(%.4f, %.4f, %.4f) -> 2s later %s teleport=%s",
                        r[0], sp.getX(), sp.getY(), sp.getZ(), tp.getX(), tp.getY(), tp.getZ(),
                        e.isValid() ? String.format("(%.4f, %.4f, %.4f)", e.getX(), e.getY(), e.getZ()) : "REMOVED/INVALID", r[4]));
            }
            plugin.getLogger().info("[frametest] results (frames hang on stone at z+1; row 1 = fixed):");
            for (String l : out) plugin.getLogger().info("[frametest] " + l);
            for (String l : out) who.sendMessage(Component.text(l, NamedTextColor.GRAY));
        }, 40L);
        ok(s, "額縁を " + rows.size() + " 個出しました。2秒後に結果を表示します(ログにも出ます)。消すには /glbbox frametest clear");
    }

    private void density(CommandSender s, BoxRuntime b, String[] a) {
        BoxData d = b.data;
        if (a.length < 3) {
            info(s, "画質: " + levelName(plugin.cfg().levelOf(d.density)) + " (" + (128 * d.density) + " px/ブロック, 地図 " + d.mapCount() + " 枚)");
            StringBuilder sb = new StringBuilder("選べるレベル:");
            for (int i = 1; i <= dev.glbbox.box.RenderConfig.MAX_LEVEL; i++) {
                int k = plugin.cfg().densityOf(i);
                if (plugin.cfg().isLocked(k)) continue;
                sb.append(" ").append(levelName(i)).append("=").append(128 * k).append("px/ブロック(")
                        .append(dev.glbbox.render.FaceGeometry.mapCount(d.sx, d.sy, d.sz, k)).append("枚)");
            }
            info(s, sb.toString());
            return;
        }
        String arg = a[2].toLowerCase(Locale.ROOT);
        int level = arg.equals("x4") ? 2 : arg.equals("x16") ? 3 : arg.equals("x36") || arg.equals("hyper") ? 4 : arg.equals("x9") ? 5 : arg.equals("x25") ? 6 : arg.equals("x49") ? 7 : arg.equals("x64") ? 8 : arg.equals("x81") ? 9 : arg.equals("x100") ? 10 : arg.equals("x121") ? 11 : arg.equals("x144") ? 12 : arg.equals("x169") ? 13 : arg.equals("x196") ? 14 : arg.equals("x225") ? 15 : arg.equals("x256") ? 16 : arg.equals("x289") ? 17 : arg.equals("x324") ? 18 : arg.equals("x361") ? 19 : arg.equals("x400") ? 20 : arg.equals("x441") ? 21 : Integer.parseInt(arg.replace("lv", ""));
        int n = plugin.boxes().setDensity(b, level);
        ok(s, "箱 '" + d.name + "' を " + levelName(plugin.cfg().levelOf(d.density)) + " (" + 128 * d.density + " px/ブロック) にしました (額縁 " + n + "/" + d.mapCount()
                + ")。モデルは自動で再フィットされます。");
        if (d.density > 1) info(s, "アップスケールの箱は、リソースパック glbbox_mapctl を有効にしたクライアントでだけ正しく見えます。");
    }

    private static String levelName(int level) {
        return level == 1 ? "lv1(標準)" : level == 2 ? "lv2(x4)" : level == 3 ? "lv3(x16)" : level == 4 ? "lv4(x36 hyper)" : level == 5 ? "lv5(x9)" : level == 6 ? "lv6(x25)" : level == 7 ? "lv7(x49)" : level == 8 ? "lv8(x64)" : level == 9 ? "lv9(x81)" : level == 10 ? "lv10(x100)" : level == 11 ? "lv11(x121)" : level == 12 ? "lv12(x144)" : level == 13 ? "lv13(x169)" : level == 14 ? "lv14(x196)" : level == 15 ? "lv15(x225)" : level == 16 ? "lv16(x256)" : level == 17 ? "lv17(x289)" : level == 18 ? "lv18(x324)" : level == 19 ? "lv19(x361)" : level == 20 ? "lv20(x400)" : level == 21 ? "lv21(x441)" : "lv" + level;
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
        if (a.length == 2 && sub.equals("render")) return filter(List.of("cpu", "gpu", "status", "budget"), a[1]);
        if (a.length == 2 && sub.equals("opt")) return filter(List.of("status", "hide", "lod", "lodstep", "parallax", "edge", "edgemin", "edgefade", "edgemotion", "tight", "idle", "minpx", "conenarrow", "cone", "conenear", "conedist", "coneblank", "lodspread", "focus", "lodtrace", "bundle", "inflight", "lag", "hidemode", "margin", "preshow", "toggles", "tiles", "gpuduty", "adapt", "minchange", "reset"), a[1]);
        if (a.length == 3 && sub.equals("opt") && a[1].equalsIgnoreCase("hidemode")) return filter(List.of("item", "entity"), a[2]);
        if (a.length == 3 && sub.equals("opt") && (a[1].equalsIgnoreCase("hide") || a[1].equalsIgnoreCase("adapt") || a[1].equalsIgnoreCase("lod") || a[1].equalsIgnoreCase("parallax") || a[1].equalsIgnoreCase("edge") || a[1].equalsIgnoreCase("bundle"))) return filter(List.of("on", "off"), a[2]);
        if (sub.equals("create") && a.length >= 3) {
            List<String> l = new ArrayList<>(CUBE_MATERIALS);
            l.add("size:");
            l.add("x4");
            l.add("x16");
            l.add("x9");
            l.add("x25");
            l.add("dynamic");
            l.add("dist:");
            if (plugin.cfg().extremeUnlocked) l.addAll(List.of("x36", "x49", "x64", "x81", "x100", "x121", "x144", "x169", "x196", "x225", "x256", "x289", "x324", "x361", "x400", "x441"));
            for (int i = 1; i <= dev.glbbox.box.RenderConfig.MAX_LEVEL; i++) if (!plugin.cfg().isLocked(plugin.cfg().densityOf(i))) l.add("lv:" + i);
            return filter(l, a[a.length - 1]);
        }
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
                case "quality": return filter(List.of("ss", "dither", "fps", "background", "mindist", "reset"), a[2]);
                case "debug": return filter(List.of("on", "off"), a[2]);
                case "dynamic": {
                    List<String> l = new ArrayList<>(List.of("off", "dist", "x4", "x9", "x16", "x25"));
                    return filter(l, a[2]);
                }
                case "density": {
                    List<String> l = new ArrayList<>();
                    for (int i = 1; i <= dev.glbbox.box.RenderConfig.MAX_LEVEL; i++) if (!plugin.cfg().isLocked(plugin.cfg().densityOf(i))) l.add(Integer.toString(i));
                    return filter(l, a[2]);
                }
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
            if (sub.equals("dynamic") && op.equals("dist")) return filter(List.of("auto", "3", "5", "8", "12"), a[3]);
            if (sub.equals("transform") && op.equals("align")) return filter(List.of("center", "ground"), a[3]);
            if (sub.equals("quality") && op.equals("background")) return filter(List.of("none", "#000000", "#101018"), a[3]);
            if (sub.equals("quality") && op.equals("mindist")) return filter(List.of("off", "1", "1.5", "2", "3"), a[3]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> src, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return src.stream().filter(x -> x.toLowerCase(Locale.ROOT).startsWith(p)).collect(Collectors.toList());
    }
}
