# 跟宫百万过圣诞（PICO Spatial VR）

用 PICO Spatial SDK（Android/Kotlin + SpatialUI）做的纯 VR 互动场景：圣诞雪夜的全景环境里，
玩家用手部追踪摸白虎「宫百万」（摸头 / 摸背 / 摸屁股各有不同反应）、捏起肉块抛给它吃，
老虎会自己在场地里走动、走过去把地上的肉吃掉。

## 一、两条硬性约束

### 1. 3D 白虎面数 ≤ 20000 面

白虎用 AI 生成的整只模型（`white_tiger.glb`，**实测 19280 面**），因为这个形态最像真老虎。
它是单体网格（没有骨骼），所以**站在场地中间不动**，动作靠「地面 → 身体枢轴 → 颈部枢轴 → 头部枢轴」
几层节点旋转实现：待机呼吸张望、摸头只偏脑袋、摸背身体侧过来回头、摸屁股扭身子回头、进食低头咀嚼。

面数在构建时打印，可直接核对：

```
adb logcat -s GongBaiwan:*     # tiger model tris=19280 (limit 20000), scale=1.85
```

场景与投喂道具是代码图元拼的，加新部件时按真机实测的单件面数做预算：

| 图元 | 面数 | 包围盒 / 说明 |
| --- | --- | --- |
| `createSphere(1f)`（默认） | 2048 | 2×2×2（半径 1） |
| `createSphere(SphereOption + ICOSAHEDRON)` | **1280** | 2×2×2，躯干 / 脑袋主力 |
| `createSphere(SphereOption + LATLON)` | 8064 | 太贵，别用 |
| `createCylinder(高度, 半径)` | 128 | 轴向沿 Y，`createCylinder(1f, 0.5f)` 正好是 1×1×1 的单位圆柱 |
| `createCone(高度, 半径)` | 64 | 轴向沿 Y，锥尖朝 +Y（耳朵 / 鼻子 / 尾巴尖） |
| `createCapsule(1f, 1f)` | 2112 | 偏贵 |
| `createTorus(1f, 0.2f)` | 2048 | 偏贵 |
| `createBox(Vector3(1,1,1), 0f)` | 12 | 直角盒（虎纹用薄盒子） |
| `createBox(size, 0.01f)` | **8972** | 圆角盒会被细分，禁用 |

两个踩过的坑：**任何 `cornerRadius > 0` 的盒子都是 8972 面**（直角盒只有 12 面），
`CapsuleOption` 的胶囊是 8192 面。另外 `createCylinder` / `createCone` 的参数顺序是
**先高度后半径**（`createCylinder(0.5f, 2f)` 的包围盒是 4×0.5×4），写反了腿会变成又粗又扁的圆盘。

### 2. 圣诞场景优先用素材库，缺的用 PICO AI Generation Service 生成

场景模型来自本机素材库 `G:\空间项目\Assets`，已导入 `app/src/main/assets/models/`：

| 工程内文件 | 来源 |
| --- | --- |
| `pine_snow.glb` | 素材库 `场景_Environment\自然_Nature\pine_snow_a.glb` |
| `snow_mound.glb` | 素材库 `场景_Environment\自然_Nature\snow_mound_a.glb` |
| `snow_tile.glb` | 素材库 `场景_Environment\地面瓦片_GroundTiles\snow_tile_a.glb` |
| `santa.glb` | 素材库 `人物_Characters\人类_Human\美式漫画风格_AmericanComic\santa_claus.glb` |
| `snowman.glb` | 素材库 `人物_Characters\幻想生物_FantasyCreature\卡通风格_Stylized\snowman_green.glb` |
| `white_tiger.glb` | **素材库没有，AI 生成**（参考图 `.assets-ref\white-tiger-ref.jpg`，任务 `63a7b0e3-61b7-4e60-8f59-47ba7fb08d4f`），白虎的正式外观 |

素材库模型都是 **2m 立方体归一化模型（包围盒 -1..1）**，所以缩放按「目标高度 / 2」算，
落位时 `y = scale`（模型中心在原点）——之前圣诞树按 3.4 倍放大又埋进地里，就是因为没按这个规则算。

雪地、雪花、彩球、串灯、礼物盒、星星这些低成本元素用代码图元生成，不额外占素材。
素材库里还缺的圣诞装饰，同样走 AI 生成：生成后放回 `Assets` 对应分类目录，再按上表方式导入 assets。

## 二、AI 生成素材的操作方式

托管 CLI 已安装（`C:\Users\26391\.pico\bin`），当前 `onPath=false`，所以统一用：

```powershell
$env:PICO_HOME="G:\pico"
# 图生 3D：参考图 → 模型
& "G:\pico-tools\cli\pico-cli.ps1" tool exec pico-sgs image_to_3d `
    --image "<参考图路径>" --model tripo-v3.1 --target-polycount 20000 --texture --wait --timeout 8m --json
# 查询 / 下载（必须带 --type 3d|image）
& "G:\pico-tools\cli\pico-cli.ps1" tool exec pico-sgs get_task '<task_id>' --type 3d --json
& "G:\pico-tools\cli\pico-cli.ps1" tool exec pico-sgs download '<task_id>' --type 3d -o "<输出前缀>" --json
```

参考图要求：单一主体、完整无遮挡、均匀光照、干净背景、标准姿态（四足站立、四腿分开，方便后续驱动）。
白虎参考图里的模型头朝 **+X**，工程里绕 Y 轴 -90° 转到 +Z 面向玩家，缩放 1.85（体长约 1.85m、肩高约 1m）。

## 三、构建与安装

```powershell
$env:GRADLE_USER_HOME="G:\dev-cache\gradle"   # 缓存全部放 G 盘
$env:JAVA_HOME="G:\pico-tools\jdk21"
$env:ANDROID_HOME="G:\pico-tools\android-sdk"
.\gradlew.bat assembleDebug --offline --console=plain

$adb="G:\pico-tools\android-sdk\platform-tools\adb.exe"
& $adb install -r app\build\outputs\apk\debug\app-debug.apk
& $adb shell am start -n com.example.gongbaiwan/.platform.LaunchActivity
```

adb server 每次调用后会被回收，安装 / 启动 / logcat 要在同一条命令里连着跑。

## 四、场景与交互

- 场景：雪地 + 松林 + 圣诞树（彩球 / 串灯 / 星星）+ 礼物盒 + 圣诞老人 + 雪人 + 飘雪 + 暖色点光，
  纯 VR Full 空间（`pico.spatial.stage.style=3`）。
- 节日氛围：木台四周 44 颗沿边灯带、四角灯柱暖光球、场地前沿两根糖果拐杖、木桩上挂冬青花环、
  额外三只礼物盒，所有灯珠都会呼吸闪烁（`Twinkle`），场地整体加了一层暖光，避免雪夜发灰。
- 传送光点：老虎周围 5 个发光圆盘 + 悬浮光球（正前方对着虎头、左右前方靠头、左右两侧贴身体）。
  用「掌心 → 指尖」当射线指着光点，光球会放大提示，捏合即瞬移过去；传送时整体平移 + 旋转场景，
  让老虎正好落在正前方，之后就能在原地摸头 / 摸身 / 投喂。场景内坐标与世界坐标通过
  `ChristmasWorld.toWorld / toStage` 互换，老虎判定点、托盘、肉块都走这套换算。
- 双通道输入：手势与手柄等价。指向 = 手掌「掌心→指尖」或手柄朝向；捏合 = `pinch > 0.62` 或手柄扳机 > 0.6；
  「伸手摸」的手柄版本是手柄位置沿朝向前移 8cm 当手心。没有手柄时自动退回纯手势，反之亦然。
- 手柄摇杆（`ControllerTracker` 读 `ControllerAction.thumbstickValue`）：
  **左摇杆**前后左右移动（把整个场景反向平移，人站着不动就等于在走），**右摇杆**左右转向（左拨 = 向左转）；
  死区 0.18，移动 1.1m/s、转向 1.6rad/s，摇杆数据 600ms 不刷新就不响应（防止断连后一直往前冲）。
- 视野升降：HUD 上的「视野升高 / 视野降低」按钮每次挪 0.12m（限幅 ±1.2m），
  够不着老虎的人可以把自己"抬"起来，本质上就是调整整个场景平面的高度。
- 手部追踪权限：`com.picovr.permission.HAND_TRACKING` 是**危险权限**，不申请的话
  `HandTrackingProvider.supportState` 会一直是 `WITHOUT_PERMISSION`、手部数据永远不来（之前「手势完全没反应」就是这个原因）。
  现在在 AndroidManifest 里声明、并在 `platform/LaunchActivity` 的 `onCreate` 里运行时申请，
  日志里能看到 `hand tracking provider started, support=SUPPORTED`。
- 场景定位：启动后用 `HMDTrackingProvider` 的头显位姿把整个场景锚定到玩家脚下（地面 = 眼睛高度 − 1.2m）
  并朝向玩家注视方向，避免出现「场景浮在上方/下方、人站在场景外」；高度 < 0.6m 的位姿视为「头显未佩戴/未定位」而忽略。
- 抚摸（按部位区分反应）：手进入虎头 34cm / 到身体中轴 42cm / 到屁股 42cm 内，按最近部位触发——
  **摸头**：只有脑袋偏过来蹭手、眯眼、尾巴慢摇；**摸背**：拱背、回头看你摸的地方；
  **摸屁股**：屁股左右晃、尾巴大幅快摆、头扭回去看。头顶冒三颗升起的爱心。
- 抛喂：捏合抓起托盘上的肉（手距肉 32cm 内）→ 抬手松手，按手速赋初速度（>0.9m/s 才算抛），
  肉带重力抛物线飞出去、落地有闷响 → 老虎**站着不动**，先转头对准肉、再低头把肉**沿弧线叼起来**（`liftProgress` 0→1），
  然后咀嚼、抬头舔嘴、冒爱心。慢慢松手就只是掉在脚下，老虎照样低头吃掉。
- 老虎站位：木台正中心 `TIGER_POS = (0, 0, -1.95)`（木台 4.8×3.2，中心 z 与老虎站位一致），不会走来走去。
- 待机：只有呼吸起伏、每隔 5 秒换个方向张望、偶尔低头嗅一下地面、身体轻微晃动。
- 玩家的可达性：开局站位直接放在老虎正前方 0.3m（站起来一伸手就能摸到虎头）；
  万一走远到离虎头 2.4m 以外超过 2 秒，整个场景会自动平移回玩家面前，不会出现「怎么都摸不到」。
- 声音：`assets/audio/` 下 12 个程序化合成的 WAV，按动作切换——
  BGM、chuff 鼻息、呼噜（摸头循环）、低鸣（摸背/摸屁股循环）、咀嚼（进食循环）、舔嘴、
  爪子落地（走动时按步频）、抛肉风声、肉落地闷响、开心啾叫、传送提示音。
- HUD 显示当前动作、抚摸次数、投喂次数与手部追踪状态。

老虎骨架（`tiger/WhiteTiger.kt`）的层级：

```
根（站位 / 朝向，整只放大 1.85 倍）
└ 身体枢轴（呼吸、俯仰、侧倾）
   └ 颈部枢轴（低头 / 偏头）
      └ 头部枢轴（蹭手、看手）
```

## 五、还没做完的事

- 互动阈值（摸头 34cm / 摸身 42cm / 抓肉 32cm / 到嘴 45cm）是按关节位置推算的，真机试完可能还要微调。
- 白虎是单体网格（无骨骼），腿不能单独动，只能整体 + 颈头动作；要真正的骨骼动画需要带骨骼的模型。
- 手柄在这台机器上 `support=DEVICE_NOT_SUPPORTED`（手柄未配对/未开机），手柄通道代码已就绪但没在真机上跑通过。
- 圣诞装饰（大花环、彩带、灯串）素材库仍然没有，可继续用 AI 生成补齐。
