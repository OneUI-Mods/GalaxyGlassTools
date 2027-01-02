# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · Español

Galaxy Glass Tools es un módulo para Vector / libxposed que aplica efectos de cristal a SystemUI, One UI Home, Samsung Capture y aplicaciones del sistema con interfaz en dispositivos Samsung Galaxy. Puedes activar o desactivar de forma independiente el Panel rápido, notificaciones y pantalla de bloqueo, panel de volumen, carpetas y dock de la pantalla de inicio, y los controles de captura.

## Compatibilidad

Funciona en dispositivos Galaxy `arm64-v8a` con Android 15 (API 35) o posterior (`targetSdk 37`). Comprueba dinámicamente las clases, métodos y campos de cada aplicación objetivo en tiempo de ejecución y aplica cada efecto solo cuando se cumplen sus requisitos.

A partir de **Android 15 (One UI 7, Beta)**, puedes aplicar efectos de cristal al dock, las carpetas y los menús de One UI Home (incluido el de pulsación prolongada), así como a los ajustes del panel Edge, SystemUI y Samsung Capture. También puedes añadir otras apps del sistema al ámbito del módulo en bloque (el soporte para One UI 7 está en fase Beta).

El dock verifica sus propias firmas de métodos, por lo que puede funcionar incluso cuando otros efectos de Inicio no están disponibles. Durante las animaciones de abrir, cerrar o cambiar de aplicación, el fondo de cristal del dock sigue con suavidad el zoom y el desplazamiento del fondo de pantalla.

## Idiomas compatibles

La interfaz está disponible en **10 idiomas**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`) y Español (`es`).

Por defecto sigue el idioma del dispositivo. En Android 13 y posteriores puedes elegir un idioma específico para esta app en **Ajustes → Aplicaciones → Galaxy Glass Tools → Idioma**.

## Instalación y configuración

1. Instala el APK de lanzamiento firmado desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest). Puedes previsualizar los efectos de cristal dentro de la app incluso antes de activar el módulo.
2. Si migras desde versiones anteriores, actualiza One UI Home Tweaks a 0.21.52 y Galaxy Capture Tools a 0.4.15 o posterior; los ajustes de cristal previos se importan automáticamente una sola vez.
3. Activa Galaxy Glass Tools en Vector u otro gestor compatible con libxposed API 102 y selecciona SystemUI, One UI Home y Samsung Capture según necesites.
4. Elige las funciones deseadas en la pestaña **Objetivos**. Para incluir otras apps del sistema, toca **Añadir todas las apps del sistema al ámbito** y aprueba la solicitud en el gestor.
5. Vuelve a abrir las aplicaciones afectadas o recarga los procesos de SystemUI y One UI Home para aplicar los cambios.

## Ámbito de aplicaciones del sistema

Los efectos se aplican a barras de herramientas, pestañas, barras de búsqueda, navegación, tarjetas, diálogos, menús emergentes y hojas inferiores estándar. La hoja de compartir, el fondo y sugerencias del Teclado Samsung y la barra de Chrome preinstalado cuentan con renderizado dedicado. Las barras de título de DeX forman parte del ámbito de SystemUI.

La selección en bloque omite demonios sin interfaz y algunas apps de Google como Google Play Store y Servicios de Google Play. Si las añades manualmente en Vector, Galaxy Glass Tools avisa de que esto podría afectar a Play Integrity o a la detección de root/Zygisk.

Selecciona **Seguir usando cristal** para mantener los efectos en esas apps, o **Quitar del ámbito** en el diálogo o en la tarjeta de aviso de la pestaña **Objetivos** para retirarlas todas con un toque.

El módulo se desacopla automáticamente de procesos aislados como los renderizadores de Chrome y de subprocesos en segundo plano sin interfaz de Servicios de Google Play (incluido `:unstable`). Para un perfil de trabajo, añade sus apps del sistema al ámbito de Vector por separado. Las pantallas de autenticación, ventanas protegidas y el teclado al introducir contraseñas conservan su aspecto nativo.

## Pestaña Gestión

- **Recargar componentes** — Con acceso root, puedes recargar One UI Home y Samsung Capture por separado. Inicio se reabre de inmediato; Samsung Capture se inicia en la siguiente captura o grabación (no disponible mientras grabas o compartes pantalla).
- **Material You** — Adapta los colores al fondo de pantalla con Material 3 Dynamic Color; si está desactivado o no es compatible, usa el tema azul estándar.
- **Licencias de código abierto** — Busca, consulta y copia el texto completo de la [licencia de la app](../LICENSE) y de las [licencias de terceros](../THIRD_PARTY_NOTICES.md) en una sola pantalla.
- **Restablecer protección contra bloqueos** — Elimina manualmente los bloqueos de todas las apps objetivo; luego reabre las apps o recarga sus procesos.

## Protección contra fallos, ahorro de energía y rendimiento

CrashGuard pausa automáticamente los hooks de un proceso que falla repetidamente justo al iniciarse (los ANR en segundo plano no cuentan) y se restablece de forma automática al cambiar la versión del módulo o de la app objetivo.

Mientras la pantalla permanece inmóvil, la captura en vivo del fondo reduce progresivamente su frecuencia hasta intervalos de 1 segundo para ahorrar batería.

El módulo usa DexKit para localizar dinámicamente objetivos como los mosaicos del Panel rápido (QuickTiles), almacenando resultados en caché en memoria y disco. Las compilaciones de lanzamiento aplican R8 para reducir el uso de memoria DEX, eliminan recursos y metadatos innecesarios, limitan los idiomas a los 10 compatibles mediante `localeFilters` y empaquetan bibliotecas nativas solo para `arm64-v8a`.

## Desarrollo y licencia

Consulta la [Guía de desarrollo](development.md) para detalles de arquitectura y compilación.

Publicado bajo la [MIT License](../LICENSE). Consulta los [avisos de terceros](../THIRD_PARTY_NOTICES.md) para las licencias de dependencias.

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
