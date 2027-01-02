# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · Português (Brasil) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

O Galaxy Glass Tools é um módulo Vector/libxposed que aplica efeitos de vidro ao SystemUI, One UI Home, Samsung Capture e aplicativos do sistema com interface nos dispositivos Samsung Galaxy. É possível ativar separadamente o Painel Rápido, notificações e tela de bloqueio, painel de volume, pastas e dock da tela inicial e controles de captura.

## Compatibilidade

Funciona em dispositivos Galaxy `arm64-v8a` com Android 15 (API 35) ou superior (`targetSdk 37`). O módulo verifica dinamicamente classes, métodos e campos de cada aplicativo alvo em tempo de execução e aplica cada efeito apenas quando os requisitos são atendidos.

A partir do **Android 15 (One UI 7, Beta)**, você pode aplicar efeitos de vidro ao dock, às pastas e aos menus do One UI Home, inclusive ao menu que aparece ao tocar e segurar um ícone. Os efeitos também estão disponíveis nas configurações do painel Edge, no SystemUI e no Samsung Capture. Você pode adicionar outros aplicativos do sistema ao escopo de uma só vez (o suporte ao One UI 7 está em Beta).

O dock verifica suas próprias assinaturas de método, podendo funcionar mesmo quando outros efeitos da tela inicial não estão disponíveis. Durante animações de abertura, fechamento ou alternância de apps, o fundo de vidro do dock acompanha suavemente o zoom e o deslocamento do papel de parede.

## Idiomas suportados

A interface oferece suporte a **10 idiomas**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`) e Español (`es`).

Por padrão, o app segue o idioma do dispositivo. No Android 13 ou superior, você pode definir o idioma apenas deste app em **Configurações → Aplicativos → Galaxy Glass Tools → Idioma**.

## Instalação e configuração

1. Instale o APK de lançamento assinado pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest). Você pode pré-visualizar os efeitos de vidro no app antes mesmo de ativar o módulo.
2. Ao migrar de versões antigas, atualize o One UI Home Tweaks para 0.21.52 e o Galaxy Capture Tools para 0.4.15 ou superior. As configurações de vidro anteriores serão importadas automaticamente uma única vez.
3. Ative o Galaxy Glass Tools no Vector ou em outro gerenciador compatível com libxposed API 102 e selecione SystemUI, One UI Home e Samsung Capture conforme necessário.
4. Escolha os recursos desejados na aba **Alvos**. Para incluir outros apps do sistema, toque em **Adicionar todos os apps do sistema ao escopo** e aprove no gerenciador.
5. Reabra os aplicativos afetados ou recarregue os processos do SystemUI e One UI Home para aplicar.

## Escopo de aplicativos do sistema

Os efeitos se aplicam a barras de ferramentas, abas, barras de pesquisa, navegação, cartões, diálogos, pop-ups e folhas inferiores padrão. A folha de compartilhamento, o fundo e sugestões do Teclado Samsung e a barra do Chrome pré-instalado têm suporte de renderização dedicado. As barras de título do DeX fazem parte do escopo do SystemUI.

A seleção em lote ignora daemons sem interface e alguns apps do Google, como Google Play Store e Google Play Services. Se você adicioná-los manualmente no Vector, o Galaxy Glass Tools avisa que isso pode afetar o Play Integrity ou a detecção de root/Zygisk.

Escolha **Manter efeito de vidro** para continuar usando nesses apps, ou **Remover do escopo** no diálogo ou no cartão de aviso na aba **Alvos** para removê-los com um toque.

O módulo se desanexa automaticamente de processos isolados (como renderizadores do Chrome) e de subprocessos em segundo plano sem interface do Google Play Services (como `:unstable`). Para perfil de trabalho, adicione os apps do sistema desse perfil separadamente no escopo do Vector. Telas de autenticação, janelas protegidas e o teclado durante a digitação de senhas mantêm a aparência nativa.

## Aba Gerenciar

- **Recarregar componentes** — Com acesso root, recarregue o One UI Home e o Samsung Capture separadamente. A tela inicial reabre imediatamente; o Samsung Capture reinicia na próxima captura ou gravação (indisponível durante gravação ou compartilhamento de tela).
- **Material You** — Usa Material 3 Dynamic Color de acordo com o papel de parede; quando desativado ou indisponível, utiliza o tema azul padrão.
- **Licenças de código aberto** — Pesquise, leia e copie o texto completo da [licença do app](../LICENSE) e das [licenças de terceiros](../THIRD_PARTY_NOTICES.md) em uma única tela.
- **Redefinir proteção contra falhas** — Limpa manualmente os bloqueios de todos os apps alvo. Reabra os apps ou recarregue seus processos para aplicar.

## Proteção contra falhas, economia de energia e desempenho

O CrashGuard pausa automaticamente os hooks de um processo que trava repetidamente logo após iniciar (ANRs em segundo plano não contam) e é redefinido automaticamente quando o módulo ou o app alvo muda de versão.

Com a tela parada, a captura ao vivo do plano de fundo reduz gradualmente a frequência até intervalos de 1 segundo para economizar bateria.

O módulo usa DexKit para localizar alvos dinamicamente (como os blocos QuickTiles) com cache em memória e disco. As builds de release usam R8 para reduzir o uso de memória DEX em cada processo, removem recursos e metadados não utilizados, restringem idiomas aos 10 suportados via `localeFilters` e empacotam bibliotecas nativas apenas para `arm64-v8a`.

## Desenvolvimento e licença

Consulte o [Guia de desenvolvimento](development.md) para detalhes de arquitetura e compilação.

Licenciado sob a [MIT License](../LICENSE). Veja os [avisos de terceiros](../THIRD_PARTY_NOTICES.md) para licenças de dependências.

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
