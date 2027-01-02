# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · 한국어 · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Galaxy의 SystemUI, One UI 홈, Samsung Capture 및 화면이 있는 시스템 앱에 글래스 효과를 적용하는 Vector / libxposed 모듈입니다. 빠른 설정창, 알림 및 잠금 화면, 볼륨 패널, 홈 폴더·독, 캡처 조작 화면을 개별적으로 켜고 끌 수 있습니다.

## 지원 환경

Android 15(API 35) 이상 `arm64-v8a` 지원 Galaxy 기기에 설치할 수 있습니다(`targetSdk 37`). 대상 앱의 클래스·메서드·필드를 런타임에 동적으로 확인해 조건이 충족된 효과만 개별 적용합니다.

**Android 15(One UI 7, Beta) 이상**에서는 One UI 홈의 독, 폴더, 길게 누르기 메뉴를 비롯한 각종 메뉴에 글래스 효과를 적용할 수 있습니다. 엣지 패널 설정, SystemUI, Samsung Capture에서도 같은 효과를 사용할 수 있으며, 다른 시스템 앱도 한 번에 적용 범위에 추가할 수 있습니다(One UI 7은 베타 지원).

독은 필요한 메서드 시그니처를 독립적으로 검증하므로 다른 홈 효과를 사용할 수 없는 환경에서도 동작할 수 있습니다. 앱을 열거나 닫고 전환하는 애니메이션 중에도 독의 글래스 배경이 배경화면의 확대·축소와 이동에 자연스럽게 따라옵니다.

## 지원 언어

앱 UI는 다음 **10개 언어**를 지원합니다.

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`), Español (`es`)

기본값은 기기 언어를 따릅니다. Android 13 이상에서는 **설정 → 애플리케이션 → Galaxy Glass Tools → 언어**에서 앱별 언어를 변경할 수 있습니다.

## 설치 및 설정

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)에서 서명된 릴리스 APK를 설치합니다. 모듈을 활성화하기 전에도 앱 내에서 글래스 효과를 미리 볼 수 있습니다.
2. 이전 앱에서 전환하는 경우 One UI Home Tweaks 0.21.52 이상, Galaxy Capture Tools 0.4.15 이상으로 업데이트하면 기존 글래스 설정을 한 번 자동으로 가져옵니다.
3. Vector 등 libxposed API 102 매니저에서 Galaxy Glass Tools를 활성화하고 필요한 대상(SystemUI, One UI 홈, Samsung Capture)을 선택합니다.
4. **적용 대상** 탭에서 원하는 기능을 켜고, 다른 시스템 앱에도 적용하려면 **모든 시스템 앱을 범위에 추가**를 눌러 매니저에서 승인합니다.
5. 대상 앱을 다시 열거나 SystemUI·One UI 홈 프로세스를 재시작해 적용합니다.

## 시스템 앱 적용 범위

기본 툴바, 탭, 검색창, 내비게이션, 카드, 대화상자, 팝업, 하단 시트에 적용됩니다. 공유 시트, 삼성 키보드 배경·추천 영역, 기본 설치 Chrome 툴바는 전용 렌더링을 지원하며, DeX 제목 표시줄은 SystemUI 범위에 포함됩니다.

UI가 없는 시스템 데몬과 Google Play 스토어, Google Play 서비스 등 일부 Google 앱은 일괄 추가에서 제외됩니다. 이러한 앱을 Vector에서 수동 추가하면 Play Integrity 판정이나 root/Zygisk 감지에 영향을 줄 수 있음을 안내합니다.

**글래스 효과 유지**를 선택하면 해당 앱에도 효과를 계속 적용하며, 경고 대화상자나 **적용 대상** 탭의 경고 카드에서 **범위에서 제거**를 눌러 한 번에 제외할 수 있습니다.

Chrome 렌더러 같은 격리 프로세스와 Google Play 서비스의 일부 비UI 백그라운드 프로세스(`:unstable` 등)에서는 모듈이 자동으로 분리됩니다.

직장 프로필에 적용하려면 해당 프로필의 시스템 앱을 Vector 범위에 별도로 추가하세요. 인증 화면, 보호된 창, 비밀번호 입력 중 키보드는 순정 표시를 유지합니다.

## 관리 탭

- **구성 요소 재시작** — Root 권한이 있으면 One UI 홈과 Samsung Capture를 개별 재시작할 수 있습니다. 홈은 즉시 다시 열리며 Samsung Capture는 다음 스크린샷/녹화 시 실행됩니다(화면 녹화·공유 중에는 불가).
- **Material You** — 켜면 Material 3 Dynamic Color로 배경화면에 맞춘 색상을 사용하며, 끄거나 미지원 기기에서는 기본 블루 테마를 사용합니다.
- **오픈소스 라이선스** — [앱 라이선스](../LICENSE)와 [오픈소스 라이브러리 라이선스](../THIRD_PARTY_NOTICES.md)를 한 화면에서 검색·열람·복사할 수 있습니다.
- **크래시 보호 초기화** — 모든 대상 앱의 차단을 수동 해제합니다. 해제 후 대상 앱을 다시 열거나 프로세스를 재시작하세요.

## 크래시 보호 · 절전 · 경량화

CrashGuard는 실행 직후 반복 충돌이 발생한 프로세스의 훅을 자동 중지합니다(백그라운드 ANR 제외). 모듈이나 대상 앱 버전이 바뀌면 보호 상태가 자동 초기화됩니다.

화면이 정지된 상태에서는 라이브 배경 캡처 간격을 점진적으로 최대 1초까지 늘려 배터리 소모를 줄입니다.

빠른 설정 타일(QuickTiles) 등은 DexKit으로 훅 대상을 동적 탐색하며 결과를 기능별로 메모리와 저장소에 캐시합니다. 릴리스 빌드는 R8 DEX 축소, 미사용 리소스·메타데이터 제거, `localeFilters`(10개 언어), `arm64-v8a` 전용 네이티브 라이브러리 구성으로 메모리와 APK 크기를 최소화합니다.

## 개발 및 라이선스

구조와 빌드 방법은 [개발자 가이드](development.md)를 참고하세요.

본 앱은 [MIT License](../LICENSE)로 배포되며, 의존성 라이선스는 [서드파티 고지](../THIRD_PARTY_NOTICES.md)에서 확인할 수 있습니다.

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
