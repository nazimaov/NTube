# N-Tube

YouTube-клиент для Android TV: без рекламы, с пропуском спонсорских вставок и управлением только с пульта.
A YouTube client for Android TV: no ads, sponsor-segment skipping, full D-pad control.

<p align="center">
  <img src="docs/brand/ntube_logo.png" alt="N-Tube" width="320">
</p>

## Скриншоты

| Главная | Музыка | Плеер |
| --- | --- | --- |
| ![Главная](docs/screenshots/home.png) | ![Музыка](docs/screenshots/music.png) | ![Плеер](docs/screenshots/player.png) |

## Возможности

- Смотрите YouTube без рекламы и без входа в аккаунт: подписки и история хранятся на телевизоре.
- Всё управляется пультом, обновляется само, на русском и английском. Без слежки и аналитики.
- Удобный плеер: качество до 4K, скорость, субтитры, режим «только звук», повтор и вперемешку.
- Автоматический пропуск спонсорских вставок.
- Поиск, голосовой ввод, каналы и плейлисты.

## Разделы

Боковое меню делит YouTube на понятные разделы, как в обычном телевизионном приложении.

| Раздел | Что внутри |
| --- | --- |
| **Главная** | «Продолжить просмотр», рекомендации, подписки, тренды |
| **Shorts** | Вертикальные ролики: Вверх и Вниз листают; лайк, комментарии, переход на канал и подписка. Лента — из подписок, понравившегося и популярного в регионе |
| **Музыка** | Свои артисты (круг с плюсом), «Рекомендации» по вашему вкусу, «Настроение и жанры» с новыми песнями вашего региона, клипы, альбомы, плейлисты |
| **Кино** | Фильмы и сериалы с фильтрами по жанру и году; подборки по странам: русские, советские, турецкие, азербайджанские, корейские (дорамы), индийские; мультфильмы, аниме, документальные, трейлеры и новинки |
| **Обзор** | Всё остальное по темам: атмосфера (камин, дождь, океан), игры, спорт, кулинария, технологии, путешествия, развлечения, обучение, прямые эфиры |
| **Детское** | Мультики, обучение, песни, танцы, сказки и любимые детские каналы |
| **История** | Всё, что вы смотрели, с полосой прогресса |
| **Библиотека** | Подписки, понравившееся, плейлисты |
| **Поиск** | Подсказки, голосовой ввод, фильтр по видео, каналам и плейлистам |
| **Настройки** | Качество, язык, моды, обновление приложения |

Внутри разделов всё делится по категориям и регионам: в «Обзоре» у каждой темы свои подтемы (например, в «Кулинарии» рецепты, национальные кухни, выпечка, быстрые блюда), в «Кино» страны и жанры, в «Музыке» настроения и жанры, в прямых эфирах можно выбрать язык (русский, türkçe, azərbaycanca, English).

## Установка

1. Скачайте `NTube.apk` из [последнего релиза](https://github.com/nazimaov/NTube/releases/latest).
2. Скопируйте на телевизор (флешка, `adb install NTube.apk` или приложение-файловый менеджер) и разрешите установку из неизвестных источников.
3. Запустите N-Tube из списка приложений. Дальше обновления придут сами.

Нужен Android TV, Google TV или приставка на Android 7.0+ (API 24).

## Сборка

```powershell
./gradlew :app:assembleDebug     # сборка
./gradlew :app:installDebug      # установка на эмулятор или ТВ
./gradlew test                   # тесты
./gradlew lint                   # линт
```

Kotlin, Jetpack Compose и `androidx.tv.material3`, Media3 (ExoPlayer), Hilt, Room, DataStore. Данные YouTube — через [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor), который используется только в модуле `:data:youtube`.

Подробности: [ТЗ](docs/SPEC.md), [прогресс](docs/PROGRESS.md), [решения](docs/DECISIONS.md), [история версий](docs/releases).

## Лицензия

NewPipeExtractor распространяется под GPLv3, поэтому N-Tube — открытый код под GPLv3.
Проект не связан с YouTube и Google. Скачивания видео и обхода платного контента здесь нет.

---

## English

N-Tube is an ad-free YouTube client for Android TV built with Kotlin, Jetpack Compose for TV and Media3. It has local subscriptions and history (no Google account needed), SponsorBlock, a YouTube Music section with your own artists and taste-based recommendations, a player with quality/speed/subtitles/audio mode, and self-update from GitHub Releases. Everything works with a remote only.

**Install:** download `NTube.apk` from the [latest release](https://github.com/nazimaov/NTube/releases/latest), sideload it on Android 7.0+ TV, allow unknown sources. **Build:** `./gradlew :app:assembleDebug`.

Licensed under GPLv3 (because of NewPipeExtractor). Not affiliated with YouTube or Google.
