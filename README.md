# Mirukoma (見るコマ)

[![Release](https://img.shields.io/github/v/release/Zeburo-source/mirukoma?label=Download%20APK&color=2ea44f)](https://github.com/Zeburo-source/mirukoma/releases)
[![Build](https://github.com/Zeburo-source/mirukoma/actions/workflows/build_push.yml/badge.svg)](https://github.com/Zeburo-source/mirukoma/actions)
[![Platform](https://img.shields.io/badge/Android-8.0%E2%80%9315%2B-3DDC84?logo=android&logoColor=white)](https://github.com/Zeburo-source/mirukoma/releases)

**Mirukoma** (*Miru* 見る — "to watch/read" + *Koma* コマ — "manga/comic panel") is an open-source manga & comic reader for Android (optimized for **Android 15** and smartphone displays), forked from [TachiyomiJ2K](https://github.com/Jays2Kings/tachiyomiJ2K).

Its core focus is **Guided Panel-by-Panel Reading** on phone screens: press your smartphone's **Volume Down / Volume Up** keys (or tap navigation zones) to glide smoothly from panel to panel with automatic framing, subtle surrounding-panel dimming, and smart sub-scrolling for wide panoramic panels.

---

## RU — О проекте

**Mirukoma** — форк читалки [TachiyomiJ2K](https://github.com/Jays2Kings/tachiyomiJ2K) для комфортного чтения комиксов и манги с экрана смартфона (включая **Android 15**):

* **Покадровый фокус по кнопкам громкости (Guided View):** при открытии страницы камера сразу фокусируется на **1-м кадре**, `Громкость вниз` плавно переводит фокус на следующий кадр (и далее на 1-й кадр следующей страницы), а `Громкость вверх` возвращает назад (при переходе на предыдущую страницу — сразу на её последний кадр).
* **Гибридное оффлайн-распознавание кадров (ML + эвристика):**
  * Встроенная компактная нейросеть **YOLO26-nano** (`LiteRT` INT8, 2.7 МБ, работает полностью оффлайн на устройстве за ~100 мс) распознаёт как рамки кадров манги, так и выступающие за рамку облачка с текстом, чтобы реплики никогда не обрезались.
  * Алгоритмический сегментатор **Recursive XY-Cut** страхует и дополняет нейросеть на западных цветных комиксах с белыми, чёрными и цветными полями.
* **Автоматическое направление чтения:** порядок обхода кадров автоматически подстраивается под режим тайтла — **справа налево (`RTL`)** для манги (включая двухколоночную 4-кому) и **слева направо (`LTR`)** для западных комиксов.
* **Адаптация под экран смартфона:**
  * Мягкое **затемнение соседних кадров** вокруг активной панели (автоматически плавно исчезает, если отдалить страницу щипком для обзора целиком).
  * **Авто-доскролл крупных кадров:** слишком широкие панорамные или высокие вертикальные кадры автоматически разбиваются на перекрывающиеся шаги по кнопкам громкости, чтобы текст оставался крупным и читаемым на узком экране телефона.
  * Центрирование кадра с учётом выреза фронтальной камеры (punch-hole cutout) на Android 15.
* **Установка рядом с оригиналом:** отдельный пакет `eu.kanade.tachiyomi.mirukoma` позволяет установить **Mirukoma** параллельно с TachiyomiJ2K или Mihon и перенести библиотеку через резервную копию (`.tachibk` / `.proto.gz`).

---

## Key Features (EN)

* **Volume-Key Panel-by-Panel Navigation:** Opens each page directly on Panel 1 and smoothly pans/zooms across panels via Volume keys or tap zones.
* **Hybrid On-Device Panel Detection:** Combines an embedded 2.7 MB INT8 `YOLO26-nano` LiteRT model (detecting both panels and protruding speech bubbles offline) with an adaptive `Recursive XY-Cut` border/gutter heuristic for western comics.
* **Automatic Reading Order (`RTL` / `LTR` / 4-koma):** Follows the series reading mode automatically.
* **Smartphone Screen Ergonomics:** Surrounds the active panel with a smooth spotlight dim mask, avoids Android 15 display cutouts, and sub-scrolls oversized panoramic/vertical panels so dialogue stays legible without manual pinching.
* **Quick Toggle in Reader:** Toggle Guided View or surrounding-panel dimming directly from the bottom bar or Paged settings sheet inside the reader.
* **Side-by-Side Installation:** Uses package ID `eu.kanade.tachiyomi.mirukoma` so it coexists cleanly alongside TachiyomiJ2K and Mihon.

---

## Building from Source

Requirements: JDK 17+ (or Android Studio JBR) and Android SDK.

```bash
./gradlew testDevDebugUnitTest assembleStandardRelease
```

Compiled APKs are output to `app/build/outputs/apk/standard/release/`.

---

## Credits, Citations & License

* **Upstream Reader Codebase:** Forked from [TachiyomiJ2K](https://github.com/Jays2Kings/tachiyomiJ2K) by Jays2Kings and original [Tachiyomi](https://mihon.app) contributors (licensed under Apache License 2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE)).
* **On-Device Panel Detection Model:** Bundled weights [`manga_panel_detector_int8.tflite`](app/src/main/assets/manga_panel_detector_int8.tflite) from [`leoxs22/manga-panel-detector-yolo26n`](https://huggingface.co/leoxs22/manga-panel-detector-yolo26n) by Leandro Narosky, fine-tuned from [Ultralytics YOLO26](https://github.com/ultralytics/ultralytics) (AGPL-3.0) on the **Manga109-s** dataset:
  * Aizawa et al., *"Building a Manga Dataset 'Manga109' with Annotations for Multimedia Applications"*, IEEE MultiMedia, 27(2), pp. 8–18, 2020.
  * Matsui et al., *"Sketch-based Manga Retrieval using Manga109 Dataset"*, Multimedia Tools and Applications, 76(20), pp. 21811–21838, 2017.

Because this distribution bundles AGPL-3.0 YOLO26-nano model weights alongside Apache-2.0 upstream code, the combined distribution of **Mirukoma** is made available as open-source under the **GNU Affero General Public License v3.0 (AGPL-3.0)** (while upstream Tachiyomi / TachiyomiJ2K source files retain their Apache-2.0 license notices).

## Disclaimer

The developer of this application does not have any affiliation with the content providers available. This project contains no images or annotations from the Manga109-s dataset.
