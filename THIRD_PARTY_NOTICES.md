# 第三方依赖与许可声明（THIRD PARTY NOTICES）

Desk Hub V1 引用了下列第三方组件。它们**各自保有原许可**，不受本项目根目录 `LICENSE`（个人免费 / 商用授权）的约束。
本文件仅作归属与合规提示，不构成法律意见。商用前请自行核对各组件在其官方渠道公布的最新许可与条款。

---

## 1. Python 服务端依赖

| 组件 | 版本 | 许可 | 用途 | 商用注意 |
|---|---|---|---|---|
| FastAPI | 0.115.6 | BSD-3-Clause | Web 框架 | 宽松，可商用 |
| Uvicorn | 0.34.0 | BSD-3-Clause | ASGI 服务器 | 宽松，可商用 |
| Pydantic | 2.10.4 | MIT | 数据校验 | 宽松，可商用 |
| Starlette | 0.41.3 | BSD-3-Clause | FastAPI 底层 | 宽松，可商用 |

本公开版本不包含任何在线语音合成依赖；手机端播报使用系统自带 TTS 引擎。

---

## 2. Android 端依赖

| 组件 | 许可 | 用途 |
|---|---|---|
| Android SDK / AndroidX（core-ktx、lifecycle、activity、compose 等） | Apache-2.0 | 应用框架与 UI |
| CameraX（camera-core / camera2 / lifecycle / view） | Apache-2.0 | 相机抽帧 |
| ML Kit Face Detection | Apache-2.0（Google 服务条款另计） | 离线人脸检测 |
| Kotlin 标准库与协程 | Apache-2.0 | 语言与异步 |
| OkHttp | Apache-2.0 | 网络通信 |
| sherpa-onnx Android JNI（`com.bihe0832.android:lib-sherpa-onnx`） | Apache-2.0 | 离线语音识别运行时 |

---

## 3. 模型权重

| 资产 | 许可 | 来源 | 商用注意 |
|---|---|---|---|
| `sherpa-onnx-streaming-zipformer-small-bilingual-zh-en` | Apache-2.0 | k2-fsa/sherpa-onnx 官方发布，模型卡由 csukuangfj 维护（Hugging Face / ModelScope） | 允许商用；需保留 Apache-2.0 许可与归属声明。训练代码源自 k2-fsa/icefall。 |

说明：该模型目录内的 `encoder/decoder/joiner/*.onnx` 与 `tokens.txt` 均为上述 Apache-2.0 资产。
Apache-2.0 要求保留版权与许可声明；建议在项目内附一份 Apache-2.0 全文。

---

## 4. 系统工具

| 工具 | 许可 | 用途 |
|---|---|---|
| Gradle 8.7 / Android Gradle Plugin | Apache-2.0 | 构建工具 |
| JDK 17（Temurin） | GPL-2.0-with-classpath-exception | 编译运行环境（未随项目分发） |

---

## 5. 归属

本项目作者：Zhesu © 2026
第三方组件版权归各自权利人所有。

如需补充某个依赖的许可全文或有遗漏，请通过 suzhe576@gmail.com 联系。
