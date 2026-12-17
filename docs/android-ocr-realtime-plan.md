> 本文记录拆仓前的方案和验证环境。当前工程目录及接入方式见 [仓库首页](../README.md) 和 [3.0 迁移说明](migration-v3.md)。

# Android 实时号码识别 SDK 方案

状态：正式 SDK 代码及 Kotlin / Java 示例已实现，实施与自动化验证记录见 [实现与验证](implementation-validation.md)。按调用方要求，本轮跳过真机；真实准确率、性能与长时间运行仍未验收。

与 [双端重构主方案](ocr-realtime-refactor-plan.md) 同步实施；号码含义、默认参数、确认条件、结果字段和验收样例保持一致。iOS 的旧 API 兼容要求适用于已有 iOS SDK，Android 首版提供独立、稳定、便于 Kotlin / Java 使用的接口，不机械复制 Swift/ObjC 的调用形式。

号码 OCR 仅使用 PP-OCRv6 Tiny ONNX + ONNX Runtime，不保留旧 OCR 后端、外部 OCR 注入、多引擎融合或失败后切换其它 OCR 的路径。条码/二维码属于独立本地解码能力，不属于文字 OCR 后端。

首要交付是准确、快速且可以长时间运行的连续识别：一次启动后不断识别并返回普通号、虚拟号、隐私号，新目标确认后自动继续，调用方无需逐次 reset。continuous 为新会话默认，singleShot 为可选单次模式。

## 1. 交付目标与平台

- Android 原生 SDK：Kotlin 实现，Kotlin / Java 均可调用。
- 预置全屏扫描页，以及可嵌入业务页面的扫描控件/会话。
- 全屏相机预览、框内号码 OCR、手机号/隐私号/虚拟号选择、高分直出与多帧确认。
- 与主方案一致的条码、二维码、secretSheet 联合确认和可选成功拍照；码识别作为独立后端。
- AAR、依赖元数据、混淆规则、模型资源、Kotlin 示例、Java 示例、Demo APK 和真机报告。
- 首版 minSdk 建议 26，与现有官方 Demo 基线一致；不宣称这是所有底层组件的最低要求。
- arm64-v8a 为首要真机 ABI；是否增加 armeabi-v7a 根据业务设备清单和内存测试决定；x86_64 仅在需要模拟器测试时提供独立测试配置。
- 固定经验证的 AGP / Gradle / JDK / CameraX / ORT 依赖组合，不在构建时自动取最新版；现有 Demo 使用 JDK 17，可作为构建基线输入。

## 2. 工程结构

建议在仓库新增 android/，划分：

- scanner-core：纯 Kotlin 的号码解析、按类型候选池、冲突处理、确认策略、目标重复抑制、连续事件和会话状态；不依赖 Android 相机或 Compose，方便 JVM 测试。
- scanner-onnx：ORT 会话、模型资源管理、图像预处理、检测、文本框矫正、识别和解码。
- scanner-camera：CameraX 采集、PreviewView、ROI 映射、图像格式转换和帧调度。
- scanner-ui：原生 View 扫描控件、遮罩及预置 Activity；Compose 通过 AndroidView 或可选适配使用，不要求所有宿主依赖 Compose。
- scanner-barcode：可选的本地码识别后端；默认发行组合若承诺兼容码能力，应在该组合中包含它。
- scanner-sdk：统一对外 facade、结果/错误接口及依赖聚合。
- sample-kotlin、sample-java：两套真实集成示例。

模块化产物通过 Maven 依赖元数据组合，不制作隐含所有依赖的 fat AAR。若提供离线接入包，需要同时包含对应 AAR、POM/模块元数据和依赖清单，不能声称单个 AAR 已包含所有传递依赖。

首版双端共享 JSON 测试夹具和模型资源清单，不共享相机实现或强行引入 JNI 规则核心。

## 3. 对外 API 设计

以下为拟定接口职责，名称在首轮接口冻结时确定，不是当前可调用的代码。

- ScanConfig：Builder 构造不可变配置，支持 scanMode、号码类型集合、归一化扫描框、置信度阈值、最低质量、通用及按类型确认次数、时间窗口、采样间隔、目标离开判定和是否需要照片等。
- DetectResult：提供 phone、privacyNumber、virtualNumber、barcode、qrcode 等业务字段和 Java getter；照片通过 URI 提供，避免把大 Bitmap 放进 Activity 返回结果。
- ScanDiagnostics：eventID、最终分数、命中帧数、确认方式、模型版本和阶段耗时。与普通成功结果分开，避免业务必须依赖诊断字段。
- ScanError：错误码、是否可重试、可读消息；权限拒绝、相机不可用、模型加载失败、配置无效分别表示。
- ScanListener：onResult / onError / onCancelled，可选 onStateChanged；不要求调用方使用 coroutine 或 Flow。
- ScanSession：bindPreview(lifecycleOwner, previewView)、start、pause、resume、reset(config)、stop、release、setTorch 等；公开方法的线程要求写明并统一检查。
- SmartScanner：创建嵌入式 ScanSession，以及预置全屏 ScannerFragment/View 连续扫描组件；singleShot 页面使用 Activity Result，Java 同样有入口。

连续模式在宿主内使用全屏 ScannerFragment/View 或自定义嵌入页面，ScanListener.onResult 可多次回调；事件随宿主生命周期绑定，不使用静态 Activity 引用、全局 callback 或无限结果列表。单次 Activity 页面通过 Activity Result 返回一次结果后结束，不能把它当成连续结果通道；两种入口委托同一 ScanSession 的不同模式策略。

配置示例：types={PHONE,VIRTUAL}、highConfidenceThreshold=0.95、minimumCandidateConfidence=0.50、minimumConfirmations=3、candidateWindowMs=2000（自适应基准）、maxCandidateWindowMs=6000、maxFrameAgeMs=2000、recognitionIntervalMs=200。正式示例必须能在 sample-kotlin / sample-java 编译运行，文档不以伪代码冒充 SDK 已实现。

所有结果、状态、错误回调在主线程。continuous 中每个 eventID 最多交付一次，确认后自动识别下一目标；singleShot 整个轮次最多成功一次。取消不回调空成功结果，stop 后待提交结果按取消策略失效。

## 4. CameraX 视频流与预览

使用 CameraX Preview + ImageAnalysis，后置相机，初始目标 1280×720，PreviewView 采用填充显示。ImageAnalysis 使用 KEEP_ONLY_LATEST；只有一个任务执行 OCR，不允许为每帧创建独立协程堆积。

首版使用易于校验的 RGBA 图像路径，不先做 JPEG 编码解码。处理 plane buffer 时必须正确处理 rowStride、pixelStride、有效宽高和 cropRect，不能假定每行紧密排列。YUV 直接处理作为后续优化，使用同一批像素与识别样例验证。

ImageProxy 在正常完成、节流跳过、异常、取消和关闭路径都必须 close；原生推理尚未结束时，不得提前释放它正在读取的底层图像。若先复制 ROI，则复制完成即可释放原帧；复制数据归推理任务持有，在 finally 中释放。

Preview 与 ImageAnalysis 使用共享 ViewPort/UseCaseGroup，布局完成后绑定；统一 rotationDegrees、显示旋转和 cropRect 的转换。扫描框跨端以归一化矩形保存，View 的 dp 尺寸只用于默认布局，不直接当像素 ROI。

默认预置页竖屏。嵌入式页面允许宿主方向与布局变化，但变化时应重算 ROI、清池并使旧 generation 失效。前置相机和镜像不作为首版默认能力；未来开放时需单独验证坐标和可读方向。

相机提供连续对焦/曝光与手电筒控制；无闪光灯设备禁用手电筒入口。可增加点击对焦，属于相机交互，不改变确认策略。

## 5. ONNX 与图像管线

完整链路：视频帧 → 方向/ROI 校正 → 检测预处理 → 检测模型 → 文本框后处理 → 文字裁剪矫正 → 识别模型 → 字典/CTC 解码 → 号码提取。

- 使用与 iOS 相同版本及 hash 的 PP-OCRv6 Tiny 模型、字典和模型配置。
- 输入通道、缩放、归一化、识别尺寸和解码以模型配置和官方参考管线为依据，不复制旧 Lite 参数。
- 先锁定 CPU 路径，单执行器串行推理，模型按需加载、复用和预热。
- 采样调度器为每次请求附加 sessionID、generation、frameID 和单调采集时间；ONNX 返回独立的不可变 OCRFrameResult。引擎不写共享候选池，由状态执行器检查版本、去重并入池；旧会话结果到达即丢弃，不再设计旧引擎置信度缺失的兼容路径。
- ORT Java API 调用保持在推理执行器；每次输入 Tensor、输出 Result 等临时原生资源及时 close，长期 OrtSession 在无在途请求后释放。
- coroutine 取消并不视为底层原生推理已停止。stop/release 先禁止新任务并使结果失效，原生调用结束后再安全销毁资源。
- 首版检测长边上限 640、识别 batch=1 是调优起点，细小分机字符的识别效果决定是否上调。
- 检查推理线程与 ORT 内部线程预算，避免 Android 线程池、OpenCV 与 ORT 同时过度并行。

此前 vivo 验证中旧 OpenCV 依赖曾发生原生符号缺失，替换依赖后推理通过。正式版本应锁定且仅打包一套 OpenCV/本地运行库；检查宿主依赖冲突、ABI、原生页大小适配和 so 加载。不能用 pickFirst 随意隐藏不兼容的同名 so。

## 6. 与 iOS 一致的业务策略

- 普通号：大陆 11 位手机号，规范化后返回数字串。
- 虚拟号：手机号加 3～4 位分机，返回“手机号转分机号”。
- 隐私号：保留实际可见数字，按统一规则输出掩码串。
- 先校验类型、格式、ROI、最低质量，再做任何确认。
- 只有号码本身可靠的单行证据且置信度 >0.95 才允许默认直出；无可靠号码级分数、跨行、改动数字的纠错结果进入累计路径。
- 0.50 以下不计票；达到最低质量但未直出的结果，在自适应窗口内达到 N 个不同帧即确认，默认 N=3，可设 N>=2。窗口默认以 2 秒为基准、6 秒为上限，按主方案用近期采集到检查延迟 L 与采样间隔预算 G 计算 W_required=L+(N-1)×G+200 ms；先更新预算再检查票，不只依靠启动时的配置验证。
- 帧采集到结果检查超过 maxFrameAgeMs（默认 2 秒）时，不可投票或直出。每候选最多保留 requiredHits 条有效来源帧，物理保留不超过窗口上限，逻辑计票只看当前有效窗口；不得跨目标、generation 或 reset 复用旧票。超过可支持处理速度时报告 processingLimited，恢复时自动解除，不降低准确性要求。
- maxFrameAgeMs 仅在来源帧首次检查、入池前应用，已及时入池的票按确认窗口到期，不能再用单帧处理延迟门槛清掉正常历史票。确认须由当前新鲜帧触发，不因定时调整窗口而单独交付旧结果。
- 相同帧、同号码、不同检测框或后处理重复候选只算一票；使用显式 frameID 与单调采集时间。
- 组合普通号+虚拟号模式只有完整虚拟号允许高分直出，普通号仍需多帧；不因上面的通用高分规则绕过该例外。各类型 requiredHits 单独计算，旧虚拟号配置不改变其它类型。
- 仅普通号模式可确认有效手机号；仅虚拟号模式必须识别到完整“手机号 + 分机号”；组合模式在可见结果中优先完整虚拟号，仅有普通号且无有效分机线索阻塞时允许累计确认后返回。分机位于识别范围之外无法推断，不保证组合模式永不返回主号；分机线索处理与清票规则采用主方案。
- 多个不同号码在框中竞争时不随机返回，提示对准单个号码。
- reset、目标丢失、后台、暂停、配置变化和关闭都清理候选并递增 generation；过期帧完成时也不能投票。
- Kotlin 的时间、Unicode/正则边界、标准化结果不得与 Swift 悄悄分叉。共用 JSON 用例定义输入、目标类型、期望号码、帧时间和预期确认时刻。

分机误线索按主方案用连续 3 个已完成且包含有效同一主号、无分机线索的帧解除，之后重新计票，不要求移开手机。候选池最多 32 个键，按确认需要和 TTL 有界保留。

连续去重按“号码类型 + 标准化值 + 当前展示目标”执行：固定同一号码留框只回调一次，B 达标不等待 A 的全局冷却；A→B→A 可重新确认。离开与场景切换采用主方案至少 3 个有效观察帧及至少 800 ms 的证据，短暂漏检或推理停顿不触发重发；仅 B 已交付或有独立的展示结束证据才解除 A 的已交付抑制，B 入队后取消不能代替已交付。相同号码无可见切换信号时支持显式重新识别。

事件队列默认容量 16，成功入队才登记该 eventID 的 pending 临时占位；主线程真正开始 onResult 时才提交 delivered 和长期去重。pause、后台、stop、reset、接收者失效或照片等待中取消的 pending 事件必须撤销自己的占位，不能删除其它已交付标记。恢复后未收到 A 的业务可以重新确认 A；已收到 A 的业务仍受去重保护。队列满时暂停确认并报告背压，不无限缓存或静默丢已入队事件。

secretSheet 在同一目标生命周期内同时确认条码及普通号/隐私号才返回，避免把两张面单的信息拼成一个结果。码后端如需模型资源，首版选择随包资源，保证首次扫描离线可用。

## 7. 生命周期与线程

ScanSession 独立于 Activity 的 View 引用管理状态。相机只绑定当前有效 LifecycleOwner；推理层只持有 Application Context，不长期持有 Activity。

- start：检查权限与配置，加载模型，绑定相机，进入 scanning；scanning 中重复 start 幂等；显式 stop → start 创建新会话。singleShot 完成后必须 reset 或 stop → start 才可再次成功。
- pause：暂停分析和清池，前台可保留预览；不累积识别任务。
- 后台/页面停止：停止分析、释放相机占用、失效旧结果，清除未确认票并取消 pending 事件/撤销其占位。恢复前台仅在用户仍希望扫描、未手动暂停且非 singleShot completed 时重绑相机；仅保留短暂停顿前 delivered 目标的去重标记，不把未回调结果当成已返回。
- 权限拒绝：嵌入式由宿主申请权限，预置页负责申请；永久拒绝提供设置入口，不反复弹请求。
- reset：同一会话开启新的识别轮次；旧推理结果不再提交。
- 连续确认：先创建 eventID/pending 占位，按主方案在主线程串行执行最终授权、提交 delivered、立即 onResult，不在三步之间异步等待；生命周期和控制请求也按主线程顺序生效。状态线程不得同步等待主线程。回调开始即视为 SDK 已交付，宿主业务失败不自动重发；回调内 stop/reset 安全影响后续事件。continuous 继续 scanning，不重绑相机或加载模型；singleShot 仅 delivered 后进入 completed，pending 取消后可恢复重认。
- stop：停止采集、清池和取消未提交成功结果；release 另负责等待在途请求安全退出后释放模型。
- 页面旋转/重建：通过 ViewModel 等保留必要状态，但不保留旧 PreviewView；不能让新页面和旧任务各自成功一次。
- 进程重建：开启新会话，不恢复候选票、不自动重发成功回调；图片 URI 的持久授权规则由返回路径明确处理。

状态迁移由同一串行状态执行器管理；CameraX 绑定/解绑与 UI 回调在主线程；推理在单独串行执行器。禁止在主线程同步等待模型或原生推理结束。

## 8. UI 与用户交互

预置页包括全屏预览、扫描框、框外遮罩、返回、手电筒和必要提示；业务号码及最终成功交互由调用方决定。内部帧数、线程、模型名不作为默认用户界面内容。

提示区分：正在准备、请将完整号码及分机号放入框内、请靠近或保持稳定、请对准单个号码、相机权限未开启、相机不可用、模型加载失败可重试。未检测到文字不弹错误，也不循环震动。

continuous 每次确认可选择轻提示，页面保持预览且自动继续，展示最近结果而非无限增长的历史列表；singleShot 可回调后关闭。关闭页面与取消语义统一，不留后台相机。自动拍照默认关闭；开启时使用 ImageCapture，先锁定事件并暂停分析，2 秒超时或失败仍只返回一次号码，之后连续模式恢复。照片通过可授权访问的 URI 返回，明确清理责任和保留时间；不把照片路径无限缓存在 SDK 内。

嵌入式控件不强行修改宿主方向、系统导航栏、窗口防休眠设置；预置页所作修改在退出时恢复。

## 9. 资源、发布与宿主集成

- 模型和字典随 SDK 资源包发布，首次使用无需下载；需要文件路径的运行时可复制到应用私有版本目录，使用临时文件+原子替换和 hash 校验，避免并发复制产生半文件。
- 多实例共享安全的模型文件准备过程，但推理实例/执行器的共享策略应明确定义；同一设备首版只允许一个活跃相机扫描会话，冲突返回可理解的 busy 错误。
- AAR 携带必要 consumer ProGuard/R8 规则与 manifest 声明；权限申请仍由宿主/预置页明确执行。
- 使用 namespace、资源前缀、可配置 FileProvider authority 和正确 URI 授权，验证多个宿主 applicationId，避免复制 Demo 包名导致冲突。
- 不要求宿主编写 JNI；锁定传递依赖和 ABI，明确版本冲突处理，不做全局依赖强制覆盖。
- 检查 release + R8、资源压缩、模型压缩/拷贝、native 库与常见宿主依赖共存；不能只验 debug APK。
- 对外发布 AAR、POM/模块元数据、sources、版本说明和模型许可清单；先发布到本地测试仓库验收，远端发布另行执行。
- 分别报告 SDK 文件大小、宿主安装包新增下载大小、安装占用和模型加载内存，不能用 Demo APK 体积代表 SDK 增量。
- 默认不记录完整手机号、不保存相机帧、不依赖联网识别；诊断日志脱敏。必要模型资源不放外部共享存储。

长时间运行期间复用 ORT Session 和图像上下文，持续释放每帧 ImageProxy、Tensor、Result、Mat 和 Bitmap。候选、去重标记、待交付事件和日志全部有界。根据耗时与热状态将正常 200 ms 采样间隔提高到 300～500 ms；只减少推理频率，不降低置信度、号码校验或确认次数。严重热状态或持续错误时暂停并提示，不通过无限重建模型恢复。

## 10. 测试与验收

1. JVM 规则测试：与 iOS 相同的 JSON 标准化和时序夹具；覆盖三类号码、分机优先、误线索解除、分机不可见时各模式行为、边界分数、同帧重复、N=2/3、按类型次数、过期、多目标、错误类型、取消及 reset；验证固定 A 不重发、A→B→C 自动连扫、A→B→A 可重扫、短暂漏检/前后台不重发、背压和回调内停机。增加 pending 取消撤销占位、delivered 后恢复仍抑制、无接收者、照片等待取消和 singleShot 取消后重认。
2. 自适应窗口时序测试：每帧 700 ms、N=3 时第 3 帧约 2100 ms 可确认；突发变慢、热降频、不同 N、窗口上限、单帧超龄、目标切换和恢复都使用假时钟验证，确认扩大窗口不放过超龄帧或跨会话票。
3. 像素/模型测试：带 rowStride 填充的帧、cropRect、旋转、ViewPort、扫描框四边、特殊屏幕比例、静态图片和录制视频输入；比较两端号码结果，浮点分数允许受控误差，不要求逐位相同。
4. 接口测试：Kotlin/Java、View/Compose 嵌入、预置 Activity、结果 URI、权限拒绝/永久拒绝/撤销和宿主销毁。
5. 生命周期测试：重复启停、后台恢复、锁屏、横竖屏/页面重建、相机被占用、模型初始化时取消、推理时 release、拍照异常；连续模式每事件只交付一次且可产生多事件，singleShot 每轮成功最多一次，停止后无相机占用和旧结果。
6. 发布测试：minSdk 基线、vivo 等实际业务机、release/R8、实际 ABI、so 冲突及目标 Android 系统的 native 兼容性；不同 applicationId 的两个示例宿主独立集成成功。
7. 准确率与性能：使用主方案相同的标注集和指标，分别输出 Android 结果；不要求不同芯片、不同 ORT 版本的每帧文本和耗时完全相同。

建议门槛沿用主方案：至少 500 段独立正样本与 500 段负样本；清晰单目标各类型完整号码正确返回率 >=98%、观察误返回率 <=0.5%；模型已就绪且不含拍照的高分直出 P95 <=500 ms，多帧确认及切换下一目标 P95 <=1.5 秒，预览目标 >=24 FPS。连续模式按每次目标展示统计正确、错误、遗漏、重复事件，不能剔除未返回样本美化正确率。以上是验收目标，尚非已验证结果。

vivo V2278A 是已有真机基线，还需覆盖最低系统设备和至少一种不同厂商设备。执行至少 2 小时持续相机推理、8 小时前台耐久、30 次前后台和 100 次启停/重置；覆盖连续换号、静止目标、无文字及三类号码，并区分充电、手电筒和热状态。测试不定期重建 SDK 或模型，观察 Java heap、native heap、RSS、ImageProxy、ORT 输出、Bitmap/Mat 及延迟时间序列；不能出现持续资源增长、永久停识别或重复事件。固定目标观察 10 分钟无重复返回，连续换号不需手动 reset；热降频/暂停的区间单独报告。

## 11. 与 iOS 同步推进

第一阶段：冻结双端业务规范、配置、结果字段和共享测试夹具；Android 同时完成纯 Kotlin 规则核心及 Java 可调用接口。

第二阶段：双端分别接 ONNX 静态图片和相机，完成一致 ROI 与帧来源记录；Android 构建正式 Gradle 模块，不在官方 Demo 内持续堆业务代码。

第三阶段：同步完成候选池、连续事件、重复抑制、单次兼容模式、生命周期、预置页、嵌入式接入和可选拍照/码识别；iOS 完成旧 API 适配，Android 完成 Kotlin/Java 示例。

第四阶段：同一数据集下分别校准与验收、修复差异、准备 SDK 产物和迁移文档。交付检查同时包含两端；一端 Demo 可运行不视为双端正式版本完成。


## 已落地：调用方选择识别后端

当前实现允许文字后端 ONNX / Google ML Kit 与条码后端 ZXing / ML Kit 独立组合。调用入口为 `ScanSession.configure(configuration, ScannerEngine, BarcodeEngine)`，单次入口为 `ScanContract(ScannerEngine, BarcodeEngine)`。旧入口保留默认 ONNX + ZXing；条码实现依赖改为显式接入。`scanner-google`、`scanner-barcode`、`scanner-barcode-mlkit` 分别封装三个可选实现，`scanner-engine-api` 为公共接口。接入、失败行为和构建参数以 README 的 Android 部分为准。
