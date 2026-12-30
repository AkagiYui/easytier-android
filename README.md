# EasyTier Android

[![Build Android](https://github.com/AkagiYui/easytier-android/actions/workflows/build.yml/badge.svg)](https://github.com/AkagiYui/easytier-android/actions/workflows/build.yml)

面向 Android 的非官方 [EasyTier](https://github.com/EasyTier/EasyTier) 客户端。支持多网络同时连接、分应用路由和独立省电策略，可查看每个节点的直连或中继状态、实际连接地址、延迟和流量。

> [!IMPORTANT]
> 内置核心基于 EasyTier **v2.7.2**，加入了[移动端省电、地址采样与入站控制补丁](native/power.patch)。具体上游提交和二进制校验值见构建产物中的 `upstream.json`。

## 下载与使用

适用于 **Android 8.0 及以上的 ARM64 设备**。在 [GitHub Actions](https://github.com/AkagiYui/easytier-android/actions/workflows/build.yml) 打开一次成功的构建，下载并解压 `EasyTier-Android-arm64-v8a`，安装 `-preview.apk`。预览包使用临时签名，跨构建更新前请备份配置。`-unsigned.apk` 需要自行签名。

在「网络」中创建配置、导入 TOML 或扫描二维码。填写网络名称、密钥和初始节点，保存后点击「连接」。默认使用系统 VPN 和智能省电。配置保存在本机，导出文件和二维码包含明文凭据，请妥善保管。

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/screenshots/overview-dark.png">
    <img width="32%" src=".github/screenshots/overview-light.png" alt="两张网络的连接概览">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/screenshots/peers-dark.png">
    <img width="32%" src=".github/screenshots/peers-light.png" alt="在线节点及连接端点">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/screenshots/mode-dark.png">
    <img width="32%" src=".github/screenshots/mode-light.png" alt="运行模式与分应用路由">
  </picture>
</p>

## 运行模式

| 模式 | 使用场景 |
| --- | --- |
| 系统 VPN | 无需 Root，多张网络共用一张虚拟网卡，可按应用分流 |
| Root 网卡 | 通过 `su` 添加组网路由，无需 Magisk，能否与其他 VPN 共存取决于路由规则 |
| 本地 SOCKS5 | 保留其他 VPN，每张网络提供带认证的 IPv4 TCP/UDP 代理。本机入站端口按需开放 |
| VPN + 外部代理 | EasyTier 接管系统 VPN，其他流量交给本机 SOCKS5。代理应用需使用仅代理模式并支持 UDP，可在设置中检测本机代理 |

智能省电按网络独立计时。熄屏且未充电时，空闲约 5 分钟后降低探测频率，15 分钟后精简重复连接，保留可用链路。收到或发出业务流量时恢复正常维护。若希望空闲时彻底断开，可改用「空闲断开」。

## 构建

使用 JDK 21、Android SDK 36、NDK 28.2.13676358、Rust stable 和 Protobuf 编译器。安装 `aarch64-linux-android` 目标后运行 `./gradlew :app:assemblePreview`。完整命令和模拟器测试见[构建工作流](.github/workflows/build.yml)。

[LGPL-3.0](LICENSE) · [第三方许可](app/src/main/assets/licenses/)
