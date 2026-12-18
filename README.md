<div align="center">

<img width="108" alt="NFC Card Control" src="assets/branding/icon.png">

# NFC Card Control

[English](README.md) &nbsp; · &nbsp; [简体中文](README.zh-CN.md)

**Choose the right access card at the reader. Keep your Xiaomi Wallet controls.**

[![Release](https://img.shields.io/github/v/release/tinelese/NFC-Card-Control?color=08796e)](https://github.com/tinelese/NFC-Card-Control/releases/latest) [![Build and test](https://github.com/tinelese/NFC-Card-Control/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/tinelese/NFC-Card-Control/actions/workflows/ci.yml) ![Android](https://img.shields.io/badge/Android-13%2B-08796e) [![LSPosed](https://img.shields.io/badge/LSPosed-API%20102-08796e)](https://modules.lsposed.org/module/io.github.tinelese.nfccardcontrol/) [![License](https://img.shields.io/badge/Apache%202.0-with%20Commons%20Clause-365b60)](LICENSE)

[Download APK](https://github.com/tinelese/NFC-Card-Control/releases/latest) &nbsp; · &nbsp; [LSPosed repository](https://modules.lsposed.org/module/io.github.tinelese.nfccardcontrol/) &nbsp; · &nbsp; [Install](docs/INSTALLATION.md) &nbsp; · &nbsp; [Compatibility](docs/COMPATIBILITY.md) &nbsp; · &nbsp; [FAQ](docs/FAQ.md) &nbsp; · &nbsp; [Report an issue](https://github.com/tinelese/NFC-Card-Control/issues/new/choose)

</div>

NFC Card Control is an LSPosed module for Xiaomi phones. It uses the current reader request and locally learned patterns to choose among cards you already have. Keep the Xiaomi swipe screen, open a dedicated card picker with a double press of the power button, or switch from a floating panel. The app UI is in Chinese.

> **Check the wallet build first.** This adapter targets Xiaomi Smart Card **26.10.09.4.f (4230)** and LSPosed **API 102**. Android 13 is the installation minimum. Check both wallet version fields before enabling the module.

> **Moving from an earlier installation?** Check the application ID even if both builds show 1.0.0 (148). Disable the previous module and restart before enabling `io.github.tinelese.nfccardcontrol`. Install separately and set up LSPosed again. See the [migration guide](docs/INSTALLATION.md).

<!-- device-gallery-start -->
## On the phone

Captured on a phone running the demo app with fictional cards and activity. The floating panel appears inside the demo app. The device frames and status bars are illustrations.

<p align="center">
  <img width="31%" alt="Cards" src="assets/screenshots/home.webp">
  <img width="31%" alt="Learning" src="assets/screenshots/learning.webp">
  <img width="31%" alt="Swipe screen" src="assets/screenshots/swipe.webp">
  <br>
  <sub>Cards &nbsp; / &nbsp; Learning &nbsp; / &nbsp; Swipe screen</sub>
</p>

<p align="center">
  <img width="31%" alt="Custom covers" src="assets/screenshots/customization.webp">
  <img width="31%" alt="Floating panel" src="assets/screenshots/overlay.webp">
  <img width="31%" alt="Dark mode" src="assets/screenshots/dark-mode.webp">
  <br>
  <sub>Custom covers &nbsp; / &nbsp; Floating panel &nbsp; / &nbsp; Dark mode</sub>
</p>

<!-- device-gallery-end -->

Choose a cover and a scene icon for each card. Light, dark and system themes apply across the app. The learning page groups recent activity by scene, reader protocol and observations awaiting review.

## From installation to the first tap

1. Start with an authorized access card that already works in Xiaomi Wallet. Keep a physical fallback. Download the release APK and its matching `.sha256` file. Compare the checksum and [signing certificate](docs/INSTALLATION.md) before installing.
2. Enable all three LSPosed scopes and restart as prompted. The scopes are Xiaomi Smart Card (`com.miui.tsmclient`), System Framework (`system`) and NFC Service (`com.android.nfc`).
3. Check the connection under **设置 → 诊断与维护**. Turn on smart selection in Xiaomi Smart Card. **简洁刷卡** controls the native screen separately. Leave it off to see the wallet animation.
4. Select a card in the app and check the wallet. Switch back in the wallet and reopen the app. Let manual priority expire before testing automatic selection. Check the reader response separately.

## How a tap selects a card

![Wallet eligibility, reader requests and local context lead to a hold, a verified switch or a limited retry](assets/diagrams/smart-selection.svg)

Imagine two doors on the same Wi-Fi network. A familiar location can narrow the list, but both doors may still look alike. A fresh, complete reader request can justify trying one card for this contact. If conflicting evidence remains, the module can keep the active card. A manual choice takes priority.

| Card type | Scene scoring | Reader matching and multi-card retries |
|---|---|---|
| Eligible ordinary access card | Yes | Yes |
| Transit card | If eligible | No |
| Bank card, authentication required or always active | Wallet handles it | No |

**No history yet?** With three eligible cards, a sequence can be **A → B → C**. After an unknown result, move away for **350 ms to 12 s** and approach again within the **45 s** round. A new request can still favor the current card. A confirmed success ends exploration. The module never cycles on a timer.

**What counts as a switch?** After the wallet accepts a request, the module checks the chip or a valid wallet record. A confirmed manual change updates the default card and recents. The visible swipe screen can refresh without sending a second activation. Only the physical reader can tell you whether the door opened.

## How the phone learns

![Learning branches for confirmed success, unknown outcomes and confirmed failure](assets/diagrams/learning.svg)

- **Capture** · Use fresh measurements from the contact. Ignore repeated callbacks for the same measurement. Activation alone adds no sample.
- **Corroborate** · A first observation can guide a later trial. With no conflicting card, two independent, consistent observations can support an inferred association. A prediction cannot confirm its own success.
- **Correct** · A parsed failure can correct recent observations. Review associations in the learning page or clear them under **设置 → 诊断与维护 → 清空学习数据**. Wallet cards stay in place.

Learning runs locally. Depending on settings, the module can use Wi-Fi, Bluetooth, cellular and location signals. The optional floating panel uses a foreground service with a notification. Redact card identifiers, radio addresses and locations before reporting an issue. [Privacy and permissions](PRIVACY.md)

## Inside the module

| Start here | What to look for |
|---|---|
| [SmartCoordinator](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/SmartCoordinator.java) · [SelectionFusion](app/src/main/java/io/github/tinelese/nfccardcontrol/core/SelectionFusion.java) | Contact lifetime, manual priority and competing signals |
| [TapExplorer](app/src/main/java/io/github/tinelese/nfccardcontrol/core/TapExplorer.java) · [ActivationController](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/ActivationController.java) | Retap timing, eligibility and activation checks |
| [DailyLearning](app/src/main/java/io/github/tinelese/nfccardcontrol/core/DailyLearning.java) · [LearningPersistence](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/LearningPersistence.java) | Evidence quality, corrections and storage limits |
| [SwipePage](app/src/main/java/io/github/tinelese/nfccardcontrol/hook/SwipePage.java) | Wallet visibility and card refresh after list rebuilds |

[Architecture](docs/ARCHITECTURE.md) · [Selection rules](docs/SMART_SELECTION.md) · [Build](docs/BUILDING.md) · [Testing](docs/TESTING.md) · [Contribute](CONTRIBUTING.md) · [Security](SECURITY.md) · [Changelog](CHANGELOG.md)

## Star History

<a href="https://www.star-history.com/#tinelese/NFC-Card-Control&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=tinelese/NFC-Card-Control&amp;type=Date&amp;theme=dark">
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=tinelese/NFC-Card-Control&amp;type=Date">
    <img alt="Star History · NFC Card Control" width="100%" src="https://api.star-history.com/svg?repos=tinelese/NFC-Card-Control&amp;type=Date">
  </picture>
</a>

## Acknowledgements and license

Thanks to the LSPosed, libxposed and Robolectric teams, and to the people who tested real readers and reported what happened on screen. Maintained independently by [tinelese](https://github.com/tinelese). This project is unaffiliated with Xiaomi.

The source is available under the [Apache License 2.0 with Commons Clause](LICENSE). The Commons Clause restricts sale as defined in the license. See [third-party notices](THIRD_PARTY_NOTICES.md) for dependency licenses.
