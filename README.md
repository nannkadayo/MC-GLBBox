# GLBBox

**マインクラフトの中に、3Dモデル(GLB)がアニメーションしながら浮かぶ「窓つきの箱」を作る Paper プラグイン。**

箱の表面に、見えない額縁(発光アイテムフレーム)と透明な地図を敷き詰めます。
その地図に、**見ている人の目の位置から逆算した透視投影**を描いて送ることで、
地図の向こう側に本物の3D空間があるように見えます。見る角度を変えれば、視差も正しくつきます。

[English README](README.en.md) ・ [仕組みの解説](docs/HOW_IT_WORKS.md)

```
        目 E ·
              ╲  ← E から地図の各ピクセルを通る光線が、箱の中のモデルに当たる点の色を描く
   ┌───────────╲──────┐ ← 地図の面(箱の表面のほぼ上 = 1/128 ブロック外側)
   │ ┌──────────╲───┐ │
   │ │  箱の内部    ◆ │ │  ◆ = モデル
   │ └──────────────┘ │
   └──────────────────┘
```

## 特徴

- **GLB(glTF 2.0)をそのまま再生**: スキン(骨)アニメーション、モーフターゲット、PBRマテリアル、テクスチャに対応。
- **箱の大きさは自由**: 各軸 1〜8 ブロック(既定 3×3×3)。後から `resize` で変更でき、モデルの大きさも `fit` で自由に決められます。
- **足が地面に着く**: `ground` で足元を箱の床に合わせます。ジャンプや屈伸に引きずられません。
- **人ごとに別々の絵を送信**: 各プレイヤーの目の位置から別々に計算し、その人にだけ送ります。何人で見ても矛盾しません。
- **約50Hzで更新**: サーバーのtick(20Hz)とは切り離して計算・送信します(設定は最大60Hz)。動きながら見ても揺れにくい作りです。
- **近づいても粗くなりにくい工夫**: ピクセル単位の厳密な透視投影、スーパーサンプリング、トライリニアのミップ、OKLab のパレット変換、距離で強さが変わるディザなど。
- **コマンドだけで操作**: 箱の作成からモデルの割り当て、アニメーション制御、画質調整、診断まで `/glbbox` で行えます。
- **MMD(PMX+VMD)の変換ツール付き**: `tools/mmd2glb.py` が、モデルとモーションを1つのアニメーション付きGLBにします。

## 要件

| 項目 | 内容 |
|---|---|
| サーバー | **Paper 26.1 以降**(Paper 26.3 / 26.1.2 で動作確認) |
| Java | **Java 25**(Paper 26.x の要件と同じ) |
| クライアント | 通常のバニラクライアント(MODは不要) |

> **注意**: 送信の高速化のために、Paper(Mojang マッピング)の内部クラスをリフレクションで呼んでいます。
> 想定と違うバージョンでは、自動的に標準の送信方法(`Player#sendMap`)へ切り替わりますが、
> その場合は更新が遅くなります。`/glbbox stats <名前>` の `fallbackSends` が増えていれば、切り替わっています。

## インストール

1. [Releases](../../releases) から `GLBBox-1.0.0.jar` をダウンロードするか、自分で[ビルド](#ビルド)します。
2. jar をサーバーの `plugins/` に入れて、サーバーを起動します。
3. `plugins/GLBBox/models/` に `.glb` を置きます(初回起動時に `sample_cube.glb` が自動で作られます)。

## クイックスタート

ゲーム内で、箱を置きたい場所を見ながら実行します(要 OP 権限)。

```
/glbbox create demo                      # 見ている場所に 3×3×3 の箱(ガラス)と額縁54個を作成
/glbbox model demo sample_cube.glb       # GLB を割り当てるとすぐ再生が始まる
/glbbox anim demo list                   # アニメーション一覧
/glbbox anim demo set Walk               # 再生するアニメーションを選ぶ
/glbbox anim demo speed 1.5              # 速度
/glbbox transform demo rotate 90         # モデルを回す (yaw pitch roll)
/glbbox quality demo ss 3                # 画質: スーパーサンプリング 1〜4
```

大きな箱と、床に足を着けた配置:

```
/glbbox create stage glass size:6x8x6    # 横6・高さ8・奥行6 の箱
/glbbox model stage miku_dance.glb
/glbbox ground stage                     # 足を床に着ける(+で浮かす、-で沈める)
```

コンソールから作る場合: `glbbox create <名前> <ブロック|air> <x> <y> <z> <ワールド>`(x,y,z は箱の最小コーナー)

## MMD のモデルとモーションを踊らせる

`tools/mmd2glb.py` が、PMX(モデル)と VMD(モーション)を1つのアニメーション付きGLBに変換します。
Python 3 の標準ライブラリだけで動きます。

```
python tools/mmd2glb.py model.pmx motion.vmd out.glb
python tools/mmd2glb.py model.pmx motion.vmd out.glb --seconds 20 --start 5 --fps 30 --scale 0.08 --tex-max 1024
```

| オプション | 既定 | 説明 |
|---|---|---|
| `--seconds N` | 全体 | 変換する長さ(秒)。0 なら最後まで |
| `--start S` | 0 | 開始位置(秒) |
| `--fps` | 30 | 焼き込みのフレームレート |
| `--scale` | 0.08 | MMD の単位を、GLB のメートルに直す倍率 |
| `--tex-max` | 1024 | これより大きいテクスチャは縮小 |

できた `out.glb` を `plugins/GLBBox/models/` に置いて、`/glbbox model <名前> out.glb` で割り当てます。

- 対応: PMX 2.0/2.1 の頂点・材質・ボーン(IK と付与を含む)、VMD のボーンキー(ベジェ補間)、TGA/BMP/PNG テクスチャ。
- **非対応**: 物理演算(髪やスカートは硬いまま)、モーフ(表情)、スフィアマップ、トゥーン。SDEF は BDEF2 として近似します。
- 髪やスカートを揺らしたい場合は、Blender(mmd_tools)などで物理を焼き込んでからGLBに書き出してください。
- **権利について**: MMD のモデルやモーションには、作者ごとの利用規約があります。リポジトリには含めず、規約を確認して使ってください。

## コマンド一覧

権限は `glbbox.admin`(既定は OP)。エイリアスは `/gbox` と `/glb`。

| コマンド | 説明 |
|---|---|
| `/glbbox create <名前> [ブロック\|air] [size:幅x高x奥\|size:N] [x y z [ワールド]]` | 箱を作成。省略時は視線の先に設置。`size:6x8x6` / `size:6` で大きさ指定(1〜8、既定3)。`air` なら中身が空の「ホログラム」(額縁だけが宙に浮く) |
| `/glbbox resize <名前> <幅> <高さ> <奥行>` | 箱の大きさを後から変更(水平方向の中心と床の高さは維持。地図は再利用、モデルは再フィット) |
| `/glbbox ground <名前> [補正]` | 足を床に接地。補正は + で浮かす / − で沈める(ブロック単位)。基準はアニメ全体の足元の中央値 |
| `/glbbox remove <名前>` | 箱と額縁を撤去 |
| `/glbbox model <名前> <ファイル\|none>` | GLB を割り当て / 外す(`models/` 内、サブフォルダ可) |
| `/glbbox models` | 使えるGLBの一覧 |
| `/glbbox anim <名前> list \| set <名前\|番号\|none> \| play \| pause \| stop \| speed <x> \| loop <true\|false> \| time <秒>` | アニメーション制御 |
| `/glbbox fit <名前> <anim\|static\|none> [サイズ\|auto]` | モデルの大きさ。サイズは最長辺のブロック数。`auto`(既定)は1ポーズが箱いっぱい(95%)になる大きさ。`anim`=アニメ全体の範囲基準 / `static`=初期姿勢 / `none`=等倍 |
| `/glbbox transform <名前> scale <x> \| offset <x y z> \| rotate <yaw pitch roll> \| align <center\|ground> \| reset` | 配置の微調整 |
| `/glbbox quality <名前> ss <1-4> \| dither <0-2> \| fps <1-60> \| background <#RRGGBB\|none> \| reset` | 箱ごとの画質設定 |
| `/glbbox info <名前>` / `list` / `tp <名前>` / `refresh <名前>` / `reload` | 情報 / 一覧 / 移動 / 額縁の再生成 / 設定とモデルの再読込 |
| `/glbbox stats <名前>` | 診断(更新間隔、1回の描画時間、視線推定の誤差、送信パケット数など) |
| `/glbbox predict [ticks]` / `predict tap <ticks>` | 視点予測の量を一時的に変更(動いたときのずれの調整) |
| `/glbbox debug <名前> [on\|off]` | 向き確認用のテストパターン |
| `/glbbox snapshot <名前> [x y z]` | 指定位置(省略時は自分の目)から見える面を `plugins/GLBBox/snapshots/` にPNGで出力 |

## 設定(`plugins/GLBBox/config.yml`)

各項目にコメントがあります。変更後は `/glbbox reload` で反映されます。主な項目:

| 項目 | 既定 | 説明 |
|---|---|---|
| `render.fps` | 30 | 1箱あたりの最大更新回数/秒(1〜60)。大きいほど滑らかですが、CPUと通信量が増えます |
| `render.threads` | 0 | 描画スレッド数。0 は自動(CPUコアの半分、最大8) |
| `render.view-distance` | 30 | この距離(ブロック)以内のプレイヤーにだけ描画を送る |
| `render.supersampling` | 2 | 1ピクセルあたり n×n サンプル(1〜4)。大きいほどきれいで重い |
| `render.motion-supersampling` / `motion-speed` | 1 / 1.5 | 見ている人が `motion-speed`(ブロック/秒)より速く動いている間は、サンプルをここまで下げる |
| `render.dither.*` | 0.10〜0.65 | 距離に応じたディザの強さ(近く弱く、遠く強く) |
| `render.prediction.*` | 有効 | 視点予測の設定 |
| `render.fps-lod` | 24 / 40 ブロックで 1/2、1/4 | 遠くのプレイヤー向けに更新頻度を落とす |
| `lighting.*` | — | 環境光、主光源、ヘッドライト、スペキュラなど |
| `frames.orientation.<面>` | なし | 面ごとの向きの補正(下記) |

## 向きの確認(初回に1度だけ)

額縁に入れた地図の向きは、クライアントの描画仕様に依存します。作成した箱に対して一度
`/glbbox debug <名前> on` を実行し、6面すべてで次が正しく見えるか確認してください。

- 面ごとの文字(N/S/W/E/D/U)が**正立して読める**
- 右上の矢印が**上向き**
- 各タイルの**左上に小さな黒い四角**がある

ずれている面があれば、`config.yml` の `frames.orientation.<面>` の `rotate`(0〜3)と `mirror` を調整し、
`/glbbox reload` → `/glbbox refresh <名前>` で反映します。確認後は `/glbbox debug <名前> off` です。

## 性能と画質の目安

開発環境(プレイヤー1人、`render.fps: 60`、スーパーサンプリング2)での実測例です。環境によって変わります。

| 項目 | 値 |
|---|---|
| 1回の描画時間 | 平均 約17 ms(1回に9タイル) |
| 描画ジョブの間隔 | 平均 約20 ms(約50 Hz) |
| 視線推定の誤差(動いているとき) | 95%点で 約0.014〜0.019 ブロック |

**近づくほど粗く見えるのは避けられません。** 地図は1ブロックあたり128ピクセルの固定解像度で、
見ている人から地図までの距離 `d`(ブロック)に対して、地図の1ピクセルは約 `0.45° / d` の角度に見えます。
大きい箱ほど遠くから眺められるので、滑らかに見えます。詳しくは [仕組みの解説](docs/HOW_IT_WORKS.md#10-画質の限界) を参照してください。

## 制限事項

- 箱の大きさは各軸 **1〜8 ブロック**(1面あたりの地図が64枚までという実装上の上限)。
- 地図は**半透明を表現できません**。エッジは「覆っている割合がしきい値以上なら不透明」で決まります。
- 色は地図のパレット(基本61色×4段階 = 244色)に限られます。
- Draco・meshopt 圧縮、法線マップ、WebP テクスチャ、カメラ・ライトは非対応です(`gltf-transform` などで展開してください)。
- アイテムフレームは、サーバーのエンティティ追跡範囲(既定 32 ブロック)の外にいるクライアントには見えません。
- Paper の内部クラスに依存します。バージョンが変わると、標準の送信方法に切り替わって遅くなることがあります。
- Folia は未検証です。

## トラブルシュート

- **額縁が足りない/壊れた**: `/glbbox info <名前>` の `frames=` が `54/54`(3×3×3の場合)でなければ `/glbbox refresh <名前>`。
- **何も映らない**: モデルが箱の外にはみ出していないか(`fit` / `transform`)、`view-distance`、`/glbbox info` の `ERROR=` を確認。
- **重い**: `supersampling` を 1 に、`fps` を下げる、`render.threads` を調整。
- **動くと揺れる**: `/glbbox stats <名前>` の「eye source」が `packet-arrival timeline (exact)` になっているか、「job start interval」が安定しているかを確認。
- **箱同士は 5 ブロック以上離してください。** 額縁はプラグインが保護します(壊す・回す・地図を取る操作はキャンセルされます)。

## ビルド

### 準備

- **JDK 25** が必要です(例: [Eclipse Temurin](https://adoptium.net/))。Gradle は同梱のラッパー(`gradlew`)が自動で取得します。
- 古いJavaが入っていると、`Gradle requires JVM 17 or later to run. Your build is currently configured to use JVM 8` のように失敗します。
  その場合は、JDK 25 の場所を `JAVA_HOME` に指定してください。

### Windows(PowerShell)

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-25"
.\gradlew.bat build
```

### Linux / macOS

```sh
export JAVA_HOME=/path/to/jdk-25
./gradlew build
```

できあがる jar は `build/libs/GLBBox-1.0.0.jar` です。`build` はテストも実行します(投影の解析的テスト、パレット照合、ジオメトリ検証、視線予測のシミュレーション)。

### その他のタスク

```sh
./gradlew test                                             # テストだけ実行
./gradlew renderDemo -Pglb=path/to/model.glb -Pout=outdir  # GLB をサーバーなしで描画して PNG に出力
./gradlew viewSim -Pglb=model.glb -Pout=dir -Pbox=6 -Pdist="6 3 1.5"  # プレイヤーから見える窓の絵を出力
```

初回のビルドは、Gradle 本体と依存ライブラリのダウンロードで数分かかります。
OneDrive などの同期フォルダーの中でビルドすると、遅くなったりファイルがロックされたりすることがあります。

## プロジェクト構成

```
src/main/java/dev/glbbox/
  glb/      GLB の読み込み(GlbLoader)、スキン・モーフ・アニメーションの評価(GlbPose)
  render/   投影(FaceView)、タイルのラスタライズとシェーディング(TileRenderer)、パレット(Palette)、箱の面の幾何(FaceGeometry)
  box/      箱の作成と管理(BoxBuilder, BoxManager)、プレイヤーごとの描画と送信(BoxRuntime)、
            視点予測(EyePredictor, MotionTaps)、高速送信(FastMapSender)
  command/  /glbbox コマンド
tools/      mmd2glb.py(PMX + VMD → GLB)
docs/       解説とサンプル画像
```

## 仕組みを知りたい方へ

[docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) に、投影の式、描画の流れ、プレイヤーごとの送信、視点予測、
そして「なぜ20Hzの壁を超えられたか」を詳しく書いています。

## ライセンス

AGPL3.0

読み込むGLBやMMDのデータは、それぞれの作者の利用規約に従ってください。
## 先駆者の方々について

このプロジェクトは、マインクラフトの地図や額縁を使って立体的な映像を見せる試みをしてきた、先駆者の方々の仕事に触発されています。
先駆者の方々への敬意を持って作っています。

もし気になったことや、相談したい場合は、お手数ですが [X (@sns_oisii)](https://x.com/sns_oisii) までご連絡ください。
内容を確認して、誠実に対応します。
