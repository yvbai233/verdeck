# 版匣 (VerDeck)

> A fast, minimalist Android utility built with **Jetpack Compose** + **Rust (JNI)** to track sideloaded / non-store apps, view live installed versions at a glance, launch them directly, and jump to custom update pages or check GitHub/GitLab releases. Licensed under **AGPL-3.0-or-later**.

---

## 产品简介

平时手机里有不少未上架应用商店（或自行通过 GitHub / 官网下载安装）的软件，每次想确认有没有新版都要挨个点进应用设置检查更新。**版匣（VerDeck）**把这些软件集中到一张精炼台账里：

- **一眼看清版本**：实时展示本机已安装版本号（等宽数字对齐），返回前台或装完新版自动刷新。
- **一点即用**：点击应用行直接打开该软件；点击右侧按钮直接调用系统默认浏览器打开自定义更新网址。
- **轻量版本对比**：填写 GitHub 或 GitLab 仓库链接后，支持一键并发拉取最新 Release 标签并与本机版本比对（GitHub 优先走 `releases/latest` 302 重定向快路径，避免 API 限流）。
- **轻量零打扰**：无后台常驻服务、无广告、无多余权限；支持置顶、手动调整顺序、搜索、导出/导入 JSON 备份（基于 Android SAF）。

---

## 技术架构与性能设计

| 层级 | 技术栈 | 核心职责 |
| --- | --- | --- |
| **原生界面** | Kotlin + Jetpack Compose + Material 3 | Android 12+ Material You 壁纸动态取色（8–11 矿物石板回退）、全屏应用选择器与编辑页（规避 M3 BottomSheet 嵌套手势卡顿）、`LruCache` 并发限流图标缓存、冷启动仅按包名查询已追踪软件 |
| **Rust 核心** | `verdeck-core` (`cdylib` via JNI, `arm64-v8a`) | `tokio` + `reqwest (rustls)` 并发更新检查、SemVer / CalVer / 预发布 / 构型后缀智能版本解析对比、URL 规范化与源识别、带互斥锁和 `sync_all` 原子写入的本地存储、panic-safe JNI 边界 |

---

## 权限说明

应用仅声明以下两项必需权限，**不申请存储权限、悬浮窗权限或应用内安装权限**：

- `android.permission.INTERNET`：仅在用户主动点击「检查更新」时访问配置的 GitHub / GitLab 接口或 Release 页面。
- `android.permission.QUERY_ALL_PACKAGES`：Android 11+ 读取本机已安装非商店软件的名称、图标及实时版本号所必需。

---

## 本地构建

### 环境要求
- JDK 17
- Rust `stable`（安装 `aarch64-linux-android` target：`rustup target add aarch64-linux-android`）
- Android SDK（`platforms;android-35`、`build-tools;35.0.0`、`ndk;27.2.12479018`）

### Windows 一键编译（PowerShell）

1. 如需本地签名 Release APK，可复制模板生成本地配置（已加入 `.gitignore`）：
   ```powershell
   Copy-Item android\keystore.properties.example android\keystore.properties
   # 按需修改其中的 storeFile / storePassword / keyAlias / keyPassword
   ```
   若不配置签名信息，脚本会构建未签名的 `verdeck-release-unsigned.apk`；若配置了密码但 `keystore` 文件尚不存在，脚本会自动使用 `keytool` 创建。

2. 执行构建脚本（依次运行 Rust 单测、Clippy、ARM64 交叉编译、Android 单测、Lint 与 Release 打包）：
   ```powershell
   .\scripts\build-release.ps1
   ```
   产物输出在 `dist/verdeck-release.apk`。

### 手动编译（Linux / macOS / CI）

```bash
# 1. Rust 测试与交叉编译（示例以 NDK 27 为例）
cargo test --manifest-path rust/verdeck-core/Cargo.toml
cargo clippy --manifest-path rust/verdeck-core/Cargo.toml --all-targets -- -D warnings

export CC_aarch64_linux_android="$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
export AR_aarch64_linux_android="$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"

cargo build --manifest-path rust/verdeck-core/Cargo.toml --release --target aarch64-linux-android
mkdir -p android/app/src/main/jniLibs/arm64-v8a
cp rust/verdeck-core/target/aarch64-linux-android/release/libverdeck_core.so android/app/src/main/jniLibs/arm64-v8a/

# 2. Android 测试、Lint 与打包
cd android
./gradlew testDebugUnitTest lintRelease assembleRelease
```

---

## GitHub Actions 自动构建与签名发版

仓库内置 [build.yml](.github/workflows/build.yml)：
- 每次推送到 `main` 或 Pull Request 自动执行 Rust 测试 / Clippy、ARM64 交叉编译、Android 单测、Lint 与 APK 构建并上传 Build Artifact。
- 推送 `v*` 标签（如 `git tag v1.0.2 && git push origin v1.0.2`）时自动发布 GitHub Release 并附带 APK 与 SHA-256 校验值。
- 如需 CI 自动输出正式签名包，可在仓库 **Settings → Secrets and variables → Actions** 中配置以下 Secrets：
  - `KEYSTORE_BASE64`：Release `.jks` 文件的 Base64 编码
  - `VERDECK_STORE_PASSWORD`：Keystore 密码
  - `VERDECK_KEY_ALIAS`：密钥别名
  - `VERDECK_KEY_PASSWORD`：密钥密码

---

## 开源协议

本项目基于 [GNU Affero General Public License v3.0 (AGPL-3.0-or-later)](LICENSE) 开源。
