# 曦码 TinyASR 并存版（自动同步构建说明与许可声明）

本分支（`tinyasr`）基于曦码官方仓库 `https://github.com/ximeiorg/Xime` 的稳定 tag（当前基线记录于 `tinyasr-upstream.json`）维护，仅增加 **TinyASR 本地离线语音识别**接入，与官方版 `com.kingzcheung.xime` 并存。

> 本改版为非官方修改版，与曦码上游作者无隶属或背书关系。最近修改日期：2026-12-29。

## 与上游的差异范围

- 包名 `com.kingzcheung.xime.tinyasr`，应用名「曦码 TinyASR」、输入法名「曦码输入法 TinyASR」（打包参数在 CI 构建前由 `scripts/apply-tinyasr-packaging.py` 注入，不在分支上跟踪 `app/build.gradle.kts` 改动以减少合并冲突）。
- 新增 `speech/TinyAsrNative.kt`、`TinyAsrSession.kt`、`TinyAsrModelProvisioner.kt`、`models/TinyAsrZhProfile.kt` 及 C JNI 桥 `app/src/main/jni/tinyasr/`。
- `AsrInferenceService` 使用 `LocalAsrSessionController` 按模型引擎分派 TinyASR 与原有 zipformer；默认「保持引擎常驻」关闭时结束即释放模型权重，且不预热模型、不加载 `tinypar`（低内存、避免换行符）。
- 预留终稿纠错接口 `speech/correction/AsrTextCorrector.kt`（默认原样透传，零常驻模型内存，超时/异常回退原文）。
- 不修改计算器、键盘布局预设、Rime 配置迁移等其他功能。

## 上游更新时如何工作

工作流：`.github/workflows/tinyasr-build.yml`（`TinyASR Upstream Sync & Build`）

- 每 6 小时定时检查 `ximeiorg/Xime` 的最新稳定 tag（`vX.Y.Z`，忽略 alpha/beta），也可在 GitHub **Actions** 页面手动运行（`workflow_dispatch`）。
- **同步阶段**：合并上游新 tag。
  - 若与 TinyASR 文件无冲突：推送到临时预构建分支 `tinyasr-next` 进入编译。
  - 若合并冲突：自动 `git merge --abort` 回滚，在本仓库 Issues 新建/追加一条「TinyASR 自动合并上游失败」通知，**不会改动 `tinyasr` 稳定分支，也不会发布坏包**。
- **构建阶段**（云端 x86_64 `ubuntu-latest`，标准 NDK `29.0.14206865` + CMake + Rust 1.101.0）：
  - 从源码全量编译曦码原生库（CMake，非预编译 `.so`），现场交叉编译 `libtinyasr.a` 和 `libtinyasr_jni.so`，下载固定 revision 的模型并按双重 SHA-256 校验。
  - 编译插件测试夹具，编译全部单测源码并运行语音/ASR 相关单元测试，再执行完整 `:app:assembleRelease`。
  - 严格校验 APK：证书指纹必须与预期证书一致（SHA-256 `41602c...54`），包名 `.tinyasr`、`versionCode` 递增、arm64-only、模型大小/哈希正确。
- **发布阶段**：以上全部通过后才把提交推入正式分支 `tinyasr`，并发布 GitHub Release（tag `v<上游版本>-tinyasr`，非 prerelease），上传：
  - `Xime-TinyASR-<版本>-arm64-v8a.apk`
  - `SHA256SUMS.txt`
  - `Xime-TinyASR-source.tar.gz`（包含子模块对应源码与说明的完整源码归档）
  - GitHub 自动附带的 Source code (zip / tar.gz)

`versionCode` 规则：上游 `versionCode` + `tinyasr-upstream.json` 里的 `version_code_offset`（默认 `100000`）+ 手动输入的 `revision`。上游升级时 `versionCode` 自动递增。若同一上游版本需重发修复包，手动触发工作流时填 `force=true, revision=1`。

## 手机端自动更新（Obtainium）

在 Obtainium 中添加仓库 URL（`https://github.com/<你的用户名>/<仓库名>`）：

- 来源选 GitHub，版本来源默认即可（tag `v3.8.0-tinyasr` 与 `versionName=3.8.0-tinyasr` 对应）。
- APK 过滤（Filter APKs by regular expression）填：`arm64-v8a\.apk$`（Release 里只有一个 APK，这样更稳妥）。
- 签名证书与初始并存版一致（SHA-256 `41602c3b...f5e9c854`），首次手动装一次初始包后，后续 Obtainium 检测新版本会自动下载覆盖更新。
- Obtainium 查询 GitHub API 走手机系统 VPN；首次配置时确保 Obtainium 在 VPN/代理可用环境运行（国内直连 GitHub API 通常可通，下载 release assets 若慢可配合镜像或代理）。

## 许可证与 GPL 合规

- 曦码：GPL-3.0（见根目录 `LICENSE`）。
- TinyASR（**包含模型文件**）：GPL-3.0-or-later（见 `app/src/main/jni/tinyasr/LICENSE.tinyasr` 与 `app/src/main/assets/licenses/`）。
- Silero VAD（`silero_vad.onnx`）：MIT License。TinyASR README 注明模型主要训练语料为 YODAS v3（CC BY 3.0，按数据集条目溯源）：<https://huggingface.co/datasets/espnet/yodas3>。
- TinyASR 固定 commit：`39021c5372df3d311c9968583c60331e03ab097b`（`dkaraush/tinyasr`）。
- 每次 Release 同时发布对应 commit 的完整源码与源码归档（含子模块、构建脚本、固定模型哈希与许可证），满足 GPLv3 §5/§6 对外分发义务。
